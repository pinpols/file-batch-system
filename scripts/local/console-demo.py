#!/usr/bin/env python3
# 用途：准备、核验和按精确租户清理本地 Console 演示配置与受控运行。
# 用法：python3 scripts/local/console-demo.py --help；参见 scripts/local/README.md。
"""复用覆盖包上传预检和业务 API，保留租户归属与运行回执。"""

import argparse
import fcntl
import getpass
import importlib.util
import json
import hashlib
import os
import re
import secrets
import subprocess
import sys
import time
import uuid
from datetime import datetime
from pathlib import Path
from urllib.parse import urlencode
from contextlib import contextmanager
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from threading import Thread
from zoneinfo import ZoneInfo

from openpyxl import load_workbook

ROOT = Path(__file__).resolve().parents[2]
INIT_SPEC = importlib.util.spec_from_file_location(
    'coverage_init', ROOT / 'scripts/data/init-coverage-tenants.py')
INIT = importlib.util.module_from_spec(INIT_SPEC)
INIT_SPEC.loader.exec_module(INIT)
DEFAULT_SPEC_PATH = ROOT / 'test-data/console-demo/samples-spec.json'
TERMINAL = {'SUCCESS', 'FAILED', 'TERMINATED', 'SUCCESS_DRY_RUN', 'FAILED_DRY_RUN'}


def load_spec(spec_path=DEFAULT_SPEC_PATH):
    path = Path(spec_path)
    if not path.is_absolute():
        path = (ROOT / path).resolve()
    return json.loads(path.read_text(encoding='utf-8'))


def env_or_default(names, fallback):
    for name in names:
        value = os.environ.get(name)
        if value is not None and value.strip():
            return value.strip()
    return fallback


def render_template(value, variables):
    if isinstance(value, str):
        rendered = value
        for key, replacement in variables.items():
            rendered = rendered.replace('{' + key + '}', str(replacement))
        return rendered
    if isinstance(value, list):
        return [render_template(item, variables) for item in value]
    if isinstance(value, dict):
        return {k: render_template(v, variables) for k, v in value.items()}
    return value


DEFAULT_SPEC = load_spec(DEFAULT_SPEC_PATH)
SOURCE = ROOT / DEFAULT_SPEC['defaults']['sourceWorkbook']
ATOMIC = DEFAULT_SPEC['defaults']['atomicPrefix']
WORKFLOW = DEFAULT_SPEC['defaults']['workflowCode']


def make_workbook(tenant, target, job_code, spec=None):
    active_spec = spec or DEFAULT_SPEC
    defaults = active_spec['defaults']
    overrides = active_spec['workbookOverrides']
    source_path = Path(defaults['sourceWorkbook'])
    if not source_path.is_absolute():
        source_path = ROOT / source_path
    with source_path.open('rb') as source:
        book = load_workbook(source)
    serial = defaults['sourceWorkflowCode']
    source_atomic = defaults['sourceAtomicJobCode']
    workflow_code = defaults['workflowCode']
    filters = {
        'job_definition': lambda row: row['job_code'] == source_atomic,
        'workflow_definition': lambda row: row['workflow_code'] == serial,
        'workflow_node': lambda row: row['workflow_code'] == serial and row['node_code'] != 'NODE_EXPORT',
        'workflow_edge': lambda row: row['workflow_code'] == serial and row['from_node_code'] != 'NODE_EXPORT',
    }
    for name in INIT.DATA_SHEETS:
        sheet = book[name]
        values = list(sheet.values)
        headers = values[0]
        sheet.delete_rows(2, sheet.max_row)
        for raw in values[1:]:
            if not any(value is not None for value in raw):
                continue
            row = dict(zip(headers, raw))
            if name in filters:
                if not filters[name](row):
                    continue
            elif name not in {'resource_queue', 'business_calendar', 'batch_window'}:
                continue
            for field in ('queue_code', 'calendar_code', 'batch_window_code', 'window_code'):
                value = row.get(field)
                if isinstance(value, str) and value.startswith('ta-cov-'):
                    row[field] = tenant + value[2:]
            row['tenant_id'] = tenant
            if name == 'job_definition':
                row.update(job_code=job_code, job_name=overrides['jobName'],
                           description=overrides['jobDescription'])
            elif name == 'workflow_definition':
                row.update(workflow_code=workflow_code, workflow_name=overrides['workflowName'],
                           description=overrides['workflowDescription'])
            elif name == 'workflow_node':
                row['workflow_code'] = workflow_code
                if row['node_code'] == 'NODE_IMPORT':
                    row.update(node_name=overrides['nodeName'], related_job_code=job_code)
            elif name == 'workflow_edge':
                row['workflow_code'] = workflow_code
                if row['to_node_code'] == 'NODE_EXPORT':
                    row['to_node_code'] = 'END'
            sheet.append([row.get(field) for field in headers])
    book.save(target)
    book.close()


def read_json(path):
    return json.loads(path.read_text(encoding='utf-8'))


def get(api, path, tenant, **params):
    query = urlencode({'tenantId': tenant, **params})
    return api.request('GET', f'/api/console/{path}?{query}', headers={'X-Tenant-Id': tenant})


def owned(api, args, receipt_path):
    if not receipt_path.exists():
        raise INIT.Stop('缺少本地准备回执，无法确认归属')
    receipt = read_json(receipt_path)
    if receipt.get('baseUrl') != api.origin or receipt.get('operator') != args.operator:
        raise INIT.Stop('回执的地址或操作者不匹配')
    record = receipt['tenants'][args.tenant]
    if record['stage'] not in ('created', 'applied'):
        raise INIT.Stop('创建或导入的结果待核对')
    current = api.detail(args.tenant)
    if (current.get('id'), current.get('tenantId'), current.get('createdBy')) != (
            record['id'], args.tenant, args.operator):
        raise INIT.Stop('租户身份与准备回执不一致')
    return record


def verify(api, args, receipt_path, run_path):
    tenant = args.tenant
    record = owned(api, args, receipt_path)
    if record['stage'] != 'applied':
        raise INIT.Stop('演示配置尚未应用')
    sample_path = run_path.with_name('sample.json')
    job_code = read_json(sample_path)['jobCode'] if sample_path.exists() else ATOMIC
    jobs = get(api, 'queries/job-definitions', tenant, exactJobCode=job_code, pageNo=1, pageSize=10)['items']
    definitions = get(api, 'queries/workflow-definitions', tenant, workflowCode=WORKFLOW,
                      pageNo=1, pageSize=10)['items']
    job = next((row for row in jobs if row.get('jobCode') == job_code and row.get('jobType') == 'ATOMIC'), None)
    definition = next((row for row in definitions if row.get('workflowCode') == WORKFLOW), None)
    if not job or not definition or definition.get('scheduleEnabled') is not False:
        raise INIT.Stop('演示定义缺失或当前调度方式不符合演示约束')
    evidence = {'tenantId': tenant, 'jobCode': job_code, 'jobId': job['id'], 'workflowId': definition['id']}
    if not run_path.exists():
        return evidence
    run_receipt = read_json(run_path)
    if not run_receipt.get('requestId'):
        query = urlencode({'tenantId': tenant})
        status = api.request(
            'GET', f'/api/console/workflow-definitions/{definition["id"]}/trigger-status?{query}',
            headers={'X-Tenant-Id': tenant, 'Idempotency-Key': run_receipt['idempotencyKey']},
        )
        if status.get('tenantId') != tenant or status.get('workflowDefinitionId') != definition['id']:
            raise INIT.Stop('原始触发回执与演示工作流不匹配')
        run_receipt['requestId'] = status['requestId']
        INIT.save(run_path, run_receipt)
    runs = get(api, 'queries/workflow-runs', tenant, requestId=run_receipt['requestId'],
               pageNo=1, pageSize=10)['items']
    run = next((row for row in runs if row.get('workflowDefinitionId') == definition['id']), None)
    evidence['requestId'] = run_receipt['requestId']
    if run is None:
        evidence['runStatus'] = 'WAITING'
        return evidence
    evidence.update(runId=run['id'], runStatus=run['runStatus'], traceId=run.get('traceId'))
    if run.get('traceId'):
        trace = get(api, 'queries/trace-snapshot', tenant, traceId=run['traceId'])
        evidence['traceMatchesRun'] = any(row.get('id') == run['id'] for row in trace['workflowRuns'])
        evidence['traceHasAtomicJob'] = any(row.get('jobCode') == job_code for row in trace['jobInstances'])
    return evidence


def invoke(api, args, receipt_path, run_path):
    tenant = args.tenant
    evidence = verify(api, args, receipt_path, run_path)
    if not run_path.exists():
        key = f'demo-run-{uuid.uuid4().hex}'
        INIT.save(run_path, {'idempotencyKey': key})
        payload = json.dumps({
            'tenantId': tenant,
            'bizDate': datetime.now(ZoneInfo(args.timezone)).date().isoformat(),
            'triggerType': 'MANUAL',
            'payload': '{}',
        }).encode()
        headers = {**api.csrf_headers(tenant, key), 'Content-Type': 'application/json'}
        request_id = api.request('POST', f'/api/console/workflow-definitions/{evidence["workflowId"]}/trigger',
                                 payload, headers)
        if not isinstance(request_id, str) or not request_id:
            raise INIT.Stop('触发响应未返回请求身份，须用原幂等键核对')
        INIT.save(run_path, {'idempotencyKey': key, 'requestId': request_id})
    deadline = time.monotonic() + args.timeout
    while True:
        evidence = verify(api, args, receipt_path, run_path)
        if evidence.get('runStatus') in TERMINAL or time.monotonic() >= deadline:
            print(json.dumps(evidence, ensure_ascii=False, indent=2))
            if (evidence.get('runStatus') != 'SUCCESS' or not evidence.get('traceMatchesRun')
                    or not evidence.get('traceHasAtomicJob')):
                raise INIT.Stop('演示运行或 Trace 回读未通过，运行回执已保留')
            return
        time.sleep(2)


def sample_write(api, tenant, key, path, payload=None, method='POST'):
    headers = api.csrf_headers(tenant, key)
    body = None
    if payload is not None:
        headers['Content-Type'] = 'application/json'
        body = json.dumps(payload, ensure_ascii=False).encode()
    return api.request(method, f'/api/console/{path}', body, headers)


@contextmanager
def notification_receiver(tenant, port, bind_host='127.0.0.1'):
    receipt_path = f'/console-demo/{tenant}'
    received = []

    class Receiver(BaseHTTPRequestHandler):
        def do_POST(self):
            if self.path != receipt_path:
                self.send_error(404)
                return
            self.connection.settimeout(5)
            try:
                length = int(self.headers.get('Content-Length', '0'))
                if not 0 < length <= 65536:
                    self.send_error(400)
                    return
                notification = json.loads(self.rfile.read(length))
            except (ValueError, TimeoutError):
                self.send_error(400)
                return
            if not isinstance(notification, dict) or notification.get('tenantId') != tenant:
                self.send_error(400)
                return
            received.append(notification.get('eventType'))
            self.send_response(200)
            self.end_headers()

        def log_message(self, *_):
            pass

    with ThreadingHTTPServer((bind_host, port), Receiver) as server:
        worker = Thread(target=server.serve_forever, daemon=True)
        worker.start()
        try:
            yield server.server_port, f'http://{bind_host}:{server.server_port}{receipt_path}', received
        finally:
            server.shutdown()
            worker.join()


def wait_sample(query, predicate, timeout, label):
    deadline = time.monotonic() + timeout
    while True:
        match = next((item for item in query() if predicate(item)), None)
        if match is not None:
            return match
        if time.monotonic() >= deadline:
            raise INIT.Stop(f'等待{label}超时，保留回执供续跑')
        time.sleep(2)


def run_sample(api, args, save, data, key, job, label, expected):
    tenant = args.tenant
    workflow_id = job['defaultWorkflowDefinitionId']
    request_key = f'{label}Request'
    if not data.get(request_key):
        data[request_key] = sample_write(
            api, tenant, f'{key}-run-{label}', f'workflow-definitions/{workflow_id}/trigger',
            {'tenantId': tenant, 'bizDate': data['bizDate'], 'triggerType': 'MANUAL', 'payload': '{}'},
        )
        save()
    run = wait_sample(
        lambda: get(api, 'queries/workflow-runs', tenant,
                    requestId=data[request_key], pageNo=1, pageSize=10)['items'],
        lambda row: row.get('workflowDefinitionId') == workflow_id and row.get('runStatus') in TERMINAL,
        args.timeout, label + ' 工作流终态',
    )
    data[f'{label}Run'] = {'id': run['id'], 'status': run['runStatus'], 'traceId': run.get('traceId')}
    save()
    if run['runStatus'] != expected or not run.get('traceId'):
        raise INIT.Stop(f'{label} 工作流终态为 {run["runStatus"]}，预期 {expected}')
    return run


def expand(api, args, receipt_path, run_path, state, spec):
    tenant = args.tenant
    existing = verify(api, args, receipt_path, run_path)
    if existing.get('runStatus') != 'SUCCESS':
        raise INIT.Stop('请先完成基础演示运行')
    record = owned(api, args, receipt_path)
    key = f'console-demo-extra-{record["id"]}'
    path = state / 'samples.json'
    data = read_json(path) if path.exists() else {
        'tenantId': tenant, 'tenantPk': record['id'],
        'bizDate': datetime.now(ZoneInfo(args.timezone)).date().isoformat(),
    }
    if data['tenantId'] != tenant or data['tenantPk'] != record['id']:
        raise INIT.Stop('扩展演示回执不属于当前租户实例')

    def save():
        INIT.save(path, data)

    def ensure(list_path, collection_key, field, value, write_path, payload, step, method='POST'):
        available = get(api, list_path, tenant, pageNo=1, pageSize=100)
        rows = available[collection_key] if collection_key else available
        match = next((row for row in rows if row.get(field) == value), None)
        if match is not None:
            return match
        sample_write(api, tenant, f'{key}-{step}', write_path, payload, method=method)
        available = get(api, list_path, tenant, pageNo=1, pageSize=100)
        rows = available[collection_key] if collection_key else available
        match = next((row for row in rows if row.get(field) == value), None)
        if match is None:
            raise INIT.Stop(f'{step} 未从当前租户回读')
        return match

    save()
    samples_spec = spec['samples']
    base_vars = {
        'tenant': tenant,
        'tenantPk': record['id'],
        'jobCode': existing['jobCode'],
    }
    file_channel_spec = render_template(samples_spec['fileChannel'], base_vars)
    file_template_spec = render_template(samples_spec['fileTemplate'], base_vars)
    template_code = file_template_spec['templateCode']
    notification_channel_spec = render_template(samples_spec['notificationChannel'], base_vars)
    notification_code = notification_channel_spec['channelCode']
    export_vars = {**base_vars, 'templateCode': template_code, 'notificationCode': notification_code}
    export_job_spec = render_template(samples_spec['exportJob'], export_vars)
    failure_job_spec = render_template(samples_spec['failureJob'], export_vars)
    export_code = export_job_spec['jobCode']
    failure_code = failure_job_spec['jobCode']
    all_vars = {**export_vars, 'exportCode': export_code, 'failureCode': failure_code}
    job_base = {'tenantId': tenant, **render_template(samples_spec['jobBase'], all_vars)}
    tenant_query = urlencode({'tenantId': tenant})

    ensure('file-channels', 'items', 'channelCode', file_channel_spec['channelCode'], 'file-channels', {
        'tenantId': tenant, **file_channel_spec,
    }, 'channel')
    template_payload = {
        'tenantId': tenant,
        **{k: v for k, v in file_template_spec.items() if k not in ('queryParamSchema', 'fieldMappings')},
        'queryParamSchemaJson': json.dumps(file_template_spec['queryParamSchema']),
        'fieldMappingsJson': json.dumps(file_template_spec['fieldMappings']),
    }
    ensure('file-templates', 'items', 'templateCode', template_code,
           'file-templates', template_payload, 'template')

    export = ensure('queries/job-definitions', 'items', 'jobCode', export_code, 'job-definitions', {
        **job_base,
        **{k: v for k, v in export_job_spec.items() if k != 'defaultParams'},
        'defaultParams': json.dumps(export_job_spec['defaultParams']),
    }, 'export-job')
    failed = ensure('queries/job-definitions', 'items', 'jobCode', failure_code, 'job-definitions', {
        **job_base,
        **{k: v for k, v in failure_job_spec.items() if k != 'defaultParams'},
        'defaultParams': json.dumps(failure_job_spec['defaultParams']),
    }, 'failure-job')

    # 补充治理与系统配置类页面样本（配额策略、告警路由、资源标签、API Key、系统参数）
    quota_spec = render_template(samples_spec['quotaPolicy'], all_vars)
    quota = ensure('quota-policies', 'items', 'policyCode', quota_spec['policyCode'], 'quota-policies', {
        'tenantId': tenant, **quota_spec,
    }, 'quota-policy')
    data['quotaPolicyCode'] = quota['policyCode']

    alert_routing_spec = render_template(samples_spec['alertRouting'], all_vars)
    alert_routing = ensure('alert-routings', 'items', 'routeCode', alert_routing_spec['routeCode'], 'alert-routings', {
        'tenantId': tenant, **alert_routing_spec,
    }, 'alert-routing')
    data['alertRoutingCode'] = alert_routing['routeCode']

    tag_specs = render_template(samples_spec['resourceTags'], all_vars)
    existing_keys = set(get(api, 'tags/keys', tenant))
    for idx, tag_spec in enumerate(tag_specs):
        if tag_spec['tagKey'] not in existing_keys:
            sample_write(api, tenant, f'{key}-tag-{idx}', f'tags?{tenant_query}', tag_spec)
    data['tagKeys'] = sorted(set(get(api, 'tags/keys', tenant)))

    api_key_spec = render_template(samples_spec['apiKey'], all_vars)
    api_key = ensure('api-keys', None, 'keyName', api_key_spec['keyName'], f'api-keys?{tenant_query}',
                     api_key_spec, 'api-key')
    data['apiKeyName'] = api_key['keyName']

    param_specs = render_template(samples_spec['systemParameters'], all_vars)
    for idx, param_spec in enumerate(param_specs):
        ensure('system-parameters', None, 'paramKey', param_spec['key'],
               f'system-parameters?{tenant_query}', param_spec, f'sys-param-{idx}', method='PUT')
    data['systemParameterKeys'] = [item['key'] for item in param_specs]
    save()

    if not data.get('approvalNo'):
        base_trace = get(api, 'queries/trace-snapshot', tenant, traceId=existing['traceId'])
        instance = next(row for row in base_trace['jobInstances'] if row['jobCode'] == existing['jobCode'])
        data['approvalNo'] = sample_write(api, tenant, f'{key}-approval', 'self-service/jobs/rerun-request', {
            'tenantId': tenant, 'jobCode': instance['jobCode'], 'bizDate': instance['bizDate'],
            'targetInstanceNo': instance['instanceNo'], 'reason': samples_spec['approvalReason'],
        })
        save()

    export_run = run_sample(api, args, save, data, key, export, 'export', 'SUCCESS')
    trace = get(api, 'queries/trace-snapshot', tenant, traceId=export_run['traceId'])
    if not trace.get('files') or not trace.get('filePipelines'):
        raise INIT.Stop('导出成功，但 Trace 未回读到生成文件和流水线')
    expected_marker = samples_spec['expectedExportContent'].encode('utf-8')
    files = []
    for row in trace['files']:
        file_id = row['id']
        details = get(api, f'queries/files/{file_id}', tenant)
        if details.get('tenantId') != tenant or not details.get('storagePath'):
            raise INIT.Stop('导出文件身份与租户不一致')
        raw = api.request('GET', f'/api/console/files/{file_id}/download?{tenant_query}',
                          headers={'X-Tenant-Id': tenant}, raw=True)
        if expected_marker not in raw:
            raise INIT.Stop('实际导出文件内容与演示输入不一致')
        files.append({'id': file_id, 'name': details['fileName'], 'bucket': details['storageBucket'],
                      'path': details['storagePath'], 'sha256': hashlib.sha256(raw).hexdigest()})
    data['files'] = files
    data['fileIds'] = [row['id'] for row in files]
    data['pipelineIds'] = [row['id'] for row in trace['filePipelines']]
    save()

    with notification_receiver(tenant, data.get('notificationPort', 0), args.notification_host) as (port, endpoint, received):
        data['notificationPort'] = port
        save()
        notification_channel_ready = False
        try:
            ensure('notifications/channels', None, 'channelCode', notification_code,
                   f'notifications/channels?{tenant_query}', {
                       **notification_channel_spec, 'configJson': json.dumps({'url': endpoint}),
                   }, 'notification-channel')
            rule_spec = render_template(samples_spec['notificationRule'], all_vars)
            ensure('notifications/rules', None, 'ruleName', rule_spec['ruleName'],
                   f'notifications/rules?{tenant_query}', rule_spec, 'notification-rule')
            notification_channel_ready = True
        except INIT.Stop as err:
            if 'HTTP 400' not in str(err):
                raise
            # 本地启用严格 HTTPS/SSRF 校验时拒绝回环回调地址：记录受限原因，继续完成失败作业、告警与审批验证。
            data['notificationChannelSkipped'] = str(err)
            save()
        failure_run = run_sample(api, args, save, data, key, failed, 'failure', 'FAILED')
        alert = wait_sample(
            lambda: get(api, 'queries/alerts', tenant, traceId=failure_run['traceId'],
                        pageNo=1, pageSize=10)['items'],
            lambda row: row.get('traceId') == failure_run['traceId'], args.timeout, '失败告警',
        )
        data['alertId'] = alert['id']
        approval = get(api, 'queries/approvals', tenant, approvalNo=data['approvalNo'], pageNo=1, pageSize=10)
        if not any(row.get('approvalNo') == data['approvalNo'] for row in approval['items']):
            raise INIT.Stop('自助重跑审批未从当前租户回读')
        save()
        if notification_channel_ready:
            logs = get(api, 'notifications/delivery-logs', tenant)
            test_delivery = next((row for row in logs if row.get('channelCode') == notification_code
                                  and row.get('eventType') == 'TEST'), None)
            if test_delivery is None:
                tested = sample_write(api, tenant, f'{key}-notification-test',
                                      f'notifications/channels/{notification_code}/test?{tenant_query}')
                data['notificationTest'] = {
                    'success': tested['success'], 'httpStatus': tested.get('httpStatus'),
                    'receivedLocally': 'TEST' in received,
                }
                save()
                logs = get(api, 'notifications/delivery-logs', tenant)
            demonstration = next((row for row in logs if row.get('channelCode') == notification_code
                                  and row.get('eventType') == 'TEST'), None)
            if demonstration is None:
                raise INIT.Stop('试发通知没有可回读的投递记录')
            data['notification'] = {
                'id': demonstration['id'], 'status': demonstration.get('deliveryStatus'),
            }
            data['terminalNotificationCount'] = sum(
                row.get('channelCode') == notification_code and row.get('eventType') == 'JOB_FAILED'
                for row in logs
            )
            save()
    print(json.dumps(data, ensure_ascii=False, indent=2))


def load_recorded_samples(state, tenant, tenant_pk):
    samples_path = state / 'samples.json'
    if not samples_path.exists():
        return [], []
    samples = read_json(samples_path)
    if samples.get('tenantId') != tenant or samples.get('tenantPk') != tenant_pk:
        raise INIT.Stop('扩展演示回执不属于当前租户实例')
    file_ids = []
    objects = []
    expected_prefix = f'outbound/DEMO_EXPORT_{tenant_pk}/'
    for entry in samples.get('files', []):
        file_id = entry.get('id')
        bucket = entry.get('bucket')
        path = entry.get('path')
        if not isinstance(file_id, int) or file_id <= 0:
            raise INIT.Stop('扩展演示回执包含非法文件 ID')
        if not isinstance(bucket, str) or not re.fullmatch(r'[a-z0-9][a-z0-9\-]{1,62}', bucket):
            raise INIT.Stop('扩展演示回执包含非法 bucket')
        if not isinstance(path, str) or not path.startswith(expected_prefix) or '..' in path.split('/'):
            raise INIT.Stop('扩展演示回执包含超出演示前缀的对象路径')
        file_ids.append(str(file_id))
        objects.append((bucket, path))
    return file_ids, objects


def cleanup_minio_objects(args, objects):
    removed = []
    if not objects:
        return removed
    for bucket, path in objects:
        primary = f'{bucket}/{path}'
        checksum = f'{bucket}/{path}.chk'
        subprocess.run(
            ['docker', 'exec', args.minio_container, 'sh', '-c',
             'mc --config-dir /tmp/mc alias set demo-clean "$1" "$MINIO_ROOT_USER" "$MINIO_ROOT_PASSWORD" >/dev/null '
             '&& mc --config-dir /tmp/mc rm --force "demo-clean/$2" >/dev/null '
             '&& (mc --config-dir /tmp/mc rm --force "demo-clean/$3" >/dev/null 2>&1 || true)',
             'sh', args.minio_internal_url, primary, checksum],
            check=True,
        )
        removed.append(primary)
    return removed


def cleanup_sql(args, record, after_api=False, recorded_file_ids=()):
    sql = Path(__file__).with_name('sql') / 'cleanup-console-demo.sql'
    command = ['docker', 'exec', '-i', args.pg_container, 'sh', '-c',
               'exec psql -X -qAt -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB" "$@"',
               'psql', '-v', f'tenant={args.tenant}', '-v', f'tenant_pk={record["id"]}',
               '-v', f'operator={args.operator}', '-v', f'apply={str(args.apply).lower()}',
               '-v', f'after_api={str(after_api).lower()}',
               '-v', f'recorded_file_ids={",".join(recorded_file_ids)}']
    completed = subprocess.run(command, input=sql.read_text(encoding='utf-8'),
                               capture_output=True, text=True, check=True)
    try:
        return json.loads(completed.stdout)
    except ValueError:
        raise INIT.Stop(completed.stdout.strip() or '数据库清理预检没有返回范围') from None


def clean(api, args, receipt_path, run_path, state):
    tenant = args.tenant
    record = owned(api, args, receipt_path)
    runs = get(api, 'queries/workflow-runs', tenant, pageNo=1, pageSize=100)
    if runs.get('hasMore') or any(row['runStatus'] not in TERMINAL for row in runs['items']):
        raise INIT.Stop('存在未终态运行或超出核验范围，须先核对再清理')
    if run_path.exists() and verify(api, args, receipt_path, run_path).get('runStatus') not in TERMINAL:
        raise INIT.Stop('本轮请求结果未核实，保留现场')
    triggers = get(api, 'ops/triggers', tenant)
    if any(row.get('tenantId') == tenant for row in triggers):
        raise INIT.Stop('演示租户仍注册了 Quartz Trigger')
    recorded_file_ids, recorded_objects = load_recorded_samples(state, tenant, record['id'])
    counts = cleanup_sql(args, record, recorded_file_ids=recorded_file_ids)
    object_scope = [f'{bucket}/{path}' for bucket, path in recorded_objects]
    print(json.dumps({'tenantId': tenant, 'verifiedRunCount': len(runs['items']),
                      'supplementalScope': counts, 'objectScope': object_scope, 'apply': args.apply}))
    if args.apply:
        response = api.request('DELETE', '/api/console/admin/test-data/by-ids?' + urlencode({'ids': tenant}),
                               headers=api.csrf_headers(tenant, f'demo-clean-{uuid.uuid4().hex}'))
        if api.exists(tenant):
            raise INIT.Stop('清理后租户仍存在，保留现场')
        cleanup_sql(args, record, after_api=True, recorded_file_ids=recorded_file_ids)
        removed_objects = cleanup_minio_objects(args, recorded_objects)
        INIT.save(state / 'cleanup.json', {
            'tenantId': tenant, 'deleted': response, 'removedObjects': removed_objects,
        })
        print(json.dumps({'deleted': response, 'removedObjects': removed_objects}, ensure_ascii=False, indent=2))


def main():
    pre_parser = argparse.ArgumentParser(add_help=False)
    pre_parser.add_argument('--spec', type=Path,
                            default=Path(env_or_default(('DEMO_SPEC_PATH',), str(DEFAULT_SPEC_PATH))))
    known, _ = pre_parser.parse_known_args()
    spec = load_spec(known.spec)
    defaults = spec['defaults']

    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('command', choices=('prepare', 'run', 'verify', 'expand', 'clean'))
    parser.add_argument('--spec', type=Path, default=known.spec, help='演示数据规格 JSON 路径')
    parser.add_argument('--tenant', default=env_or_default(('DEMO_TENANT',), defaults['tenant']))
    parser.add_argument('--base-url', default=env_or_default(
        ('DEMO_BASE_URL', 'BATCH_CONSOLE_BASE_URL'), defaults['baseUrl']))
    parser.add_argument('--operator', default=env_or_default(('DEMO_OPERATOR',), defaults['operator']))
    parser.add_argument('--timezone', default=env_or_default(
        ('BATCH_TIMEZONE_DEFAULT_ZONE', 'TZ'), defaults['timezone']))
    parser.add_argument('--allow-local-bypass', action='store_true')
    parser.add_argument('--password-stdin', action='store_true',
                        help='从标准输入读取管理员密码（非交互认证模式）')
    parser.add_argument('--state-dir', type=Path,
                        default=Path(env_or_default(('DEMO_STATE_DIR',), str(ROOT / defaults['stateDir']))))
    parser.add_argument('--timeout', type=int,
                        default=int(env_or_default(('DEMO_TIMEOUT_SECONDS',), str(defaults['timeoutSeconds']))))
    parser.add_argument('--pg-container',
                        default=env_or_default(('DEMO_PG_CONTAINER',), defaults['pgContainer']))
    parser.add_argument('--minio-container',
                        default=env_or_default(('DEMO_MINIO_CONTAINER',), defaults['minioContainer']))
    parser.add_argument('--minio-internal-url',
                        default=env_or_default(('DEMO_MINIO_INTERNAL_URL',), defaults['minioInternalUrl']))
    parser.add_argument('--notification-host',
                        default=env_or_default(('DEMO_NOTIFICATION_HOST',), defaults['notificationBindHost']))
    parser.add_argument('--apply', action='store_true', help='仅用于执行已经核对范围的 clean')
    args = parser.parse_args()
    if not re.fullmatch(r'dev-console-demo(?:-[a-z0-9]{1,16})?', args.tenant):
        parser.error('仅接受 dev-console-demo 或 dev-console-demo-<字母数字后缀>')
    if args.apply and args.command != 'clean':
        parser.error('--apply 仅用于 clean')
    try:
        api = INIT.Api(INIT.local_origin(args.base_url))
        if args.allow_local_bypass:
            password = None
        elif args.password_stdin:
            password = sys.stdin.readline().rstrip('\r\n')
        else:
            password = getpass.getpass('本机 Console 管理员密码：')
        api.login(args.operator, password, args.allow_local_bypass)
        state = args.state_dir.expanduser().resolve() / args.tenant
        state.mkdir(mode=0o700, parents=True, exist_ok=True)
        receipt_path = state / 'tenant.json'
        run_path = state / 'run.json'
        with (state / 'lock').open('a', encoding='utf-8') as lock:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
            cleanup_path = state / 'cleanup.json'
            if cleanup_path.exists():
                if api.exists(args.tenant):
                    raise INIT.Stop('本批次已清理，但目标租户已被重新占用')
                if args.command == 'clean':
                    if args.apply:
                        record = read_json(receipt_path)['tenants'][args.tenant]
                        recorded_file_ids, _ = load_recorded_samples(state, args.tenant, record['id'])
                        cleanup_sql(args, record, after_api=True, recorded_file_ids=recorded_file_ids)
                    print(cleanup_path.read_text(encoding='utf-8'), end='')
                    return 0
                if args.command != 'prepare':
                    raise INIT.Stop('本批次已清理，请先运行 prepare')
                archived = state / 'history' / uuid.uuid4().hex
                archived.mkdir(parents=True)
                for path in (receipt_path, run_path, state / 'package.xlsx', state / 'sample.json', state / 'samples.json', cleanup_path):
                    if path.exists():
                        path.rename(archived / path.name)
            if args.command == 'prepare':
                workbook = state / 'package.xlsx'
                if not receipt_path.exists():
                    # 资产 ID 缓存按租户和作业编码命中，重建批次使用新编码避免引用上一批已删除的资产。
                    job_code = f'{defaults["atomicPrefix"]}_{uuid.uuid4().hex[:12].upper()}'
                    make_workbook(args.tenant, workbook, job_code, spec=spec)
                    INIT.save(state / 'sample.json', {'jobCode': job_code})
                INIT.run(api, {args.tenant: workbook}, receipt_path, api.origin, args.operator, '-admin',
                         {args.tenant: 'Aa1!' + secrets.token_urlsafe(24)}, True)
            if args.command in ('prepare', 'verify'):
                print(json.dumps(verify(api, args, receipt_path, run_path), ensure_ascii=False, indent=2))
            elif args.command == 'run':
                invoke(api, args, receipt_path, run_path)
            elif args.command == 'expand':
                expand(api, args, receipt_path, run_path, state, spec)
            else:
                clean(api, args, receipt_path, run_path, state)
        return 0
    except (INIT.Stop, OSError, ValueError, KeyError, subprocess.CalledProcessError) as error:
        print(f'演示命令停止：{error}', file=sys.stderr)
        return 1


if __name__ == '__main__':
    sys.exit(main())
