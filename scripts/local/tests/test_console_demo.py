#!/usr/bin/env python3
# 用途：核验演示工作簿的租户、批次作业及手动 DAG 约束。
# 用法：python3 -m unittest discover -s scripts/local/tests -p 'test_console_demo.py'。
import importlib.util
import tempfile
import unittest
from pathlib import Path

from openpyxl import load_workbook

SPEC = importlib.util.spec_from_file_location(
    'console_demo', Path(__file__).resolve().parents[1] / 'console-demo.py')
demo = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(demo)


class WorkbookTest(unittest.TestCase):
    def test_manual_dag_and_readonly_job_are_scoped_to_each_batch(self):
        with tempfile.TemporaryDirectory() as temp:
            workbook_path = Path(temp) / 'package.xlsx'
            for code in ('DEMO_ATOMIC_FIRST', 'DEMO_ATOMIC_SECOND'):
                tenant = 'dev-console-demo-test'
                demo.make_workbook(tenant, workbook_path, code)
                book = load_workbook(workbook_path, read_only=True, data_only=True)
                try:
                    sheets = {}
                    for name in demo.INIT.DATA_SHEETS:
                        rows = iter(book[name].values)
                        headers = next(rows)
                        sheets[name] = [dict(zip(headers, row)) for row in rows]
                        self.assertTrue(all(row['tenant_id'] == tenant for row in sheets[name]))
                    [job] = sheets['job_definition']
                    [graph] = sheets['workflow_definition']
                    self.assertEqual(job['job_code'], code)
                    self.assertEqual(job['job_type'], 'ATOMIC')
                    self.assertEqual(job['schedule_type'], 'MANUAL')
                    self.assertIn('SELECT 1', job['default_params'])
                    self.assertFalse(graph['schedule_enabled'])
                    self.assertEqual(graph['schedule_type'], 'MANUAL')
                    self.assertEqual([node['related_job_code'] for node in sheets['workflow_node']
                                      if node['node_type'] == 'JOB'], [code])
                    self.assertEqual([(edge['from_node_code'], edge['to_node_code'])
                                      for edge in sheets['workflow_edge']],
                                     [('START', 'NODE_IMPORT'), ('NODE_IMPORT', 'END')])
                    self.assertFalse(sheets['file_channel_config'])
                finally:
                    book.close()

    def test_load_recorded_samples_validates_tenant_and_export_prefix(self):
        with tempfile.TemporaryDirectory() as temp:
            state = Path(temp)
            (state / 'samples.json').write_text(
                '{"tenantId":"dev-console-demo","tenantPk":82,"files":['
                '{"id":15587,"bucket":"batch-dev","path":"outbound/DEMO_EXPORT_82/2026-12-04/demo.csv"}]}',
                encoding='utf-8',
            )
            file_ids, objects = demo.load_recorded_samples(state, 'dev-console-demo', 82)
            self.assertEqual(file_ids, ['15587'])
            self.assertEqual(objects, [('batch-dev', 'outbound/DEMO_EXPORT_82/2026-12-04/demo.csv')])

            (state / 'samples.json').write_text(
                '{"tenantId":"dev-console-demo","tenantPk":82,"files":['
                '{"id":15587,"bucket":"batch-dev","path":"outbound/OTHER/demo.csv"}]}',
                encoding='utf-8',
            )
            with self.assertRaises(demo.INIT.Stop):
                demo.load_recorded_samples(state, 'dev-console-demo', 82)

    def test_spec_data_separation_and_placeholder_rendering(self):
        spec = demo.load_spec()
        self.assertIn('defaults', spec)
        self.assertIn('samples', spec)
        rendered = demo.render_template(
            spec['samples']['quotaPolicy'],
            {'tenant': 'dev-console-demo', 'tenantPk': 99},
        )
        self.assertEqual(rendered['policyCode'], 'demo-quota-99')
        self.assertEqual(
            demo.render_template(spec['samples']['alertRouting'], {'tenantPk': 99})['routeCode'],
            'demo-route-99',
        )
