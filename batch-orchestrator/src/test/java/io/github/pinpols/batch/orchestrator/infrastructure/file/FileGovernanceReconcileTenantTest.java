package io.github.pinpols.batch.orchestrator.infrastructure.file;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import io.github.pinpols.batch.common.config.FilesystemStorageProperties;
import io.github.pinpols.batch.common.config.KafkaNamespaceProperties;
import io.github.pinpols.batch.common.config.S3StorageProperties;
import io.github.pinpols.batch.common.config.StorageBackendProperties;
import io.github.pinpols.batch.common.enums.TenantStatus;
import io.github.pinpols.batch.common.rls.RlsTenantContextHolder;
import io.github.pinpols.batch.common.storage.ingress.ImportIngressOwnershipIdentity;
import io.github.pinpols.batch.orchestrator.config.FileGovernanceProperties;
import io.github.pinpols.batch.orchestrator.infrastructure.file.S3GovernanceStorage.ReconcilePage;
import io.github.pinpols.batch.orchestrator.infrastructure.file.S3GovernanceStorage.StorageObjectView;
import io.github.pinpols.batch.orchestrator.mapper.FileGovernanceMapper;
import io.github.pinpols.batch.orchestrator.mapper.FileGovernanceReconcileCursorMapper.Advance;

@DisplayName("对象对账按 ingress 路径登记租户")
class FileGovernanceReconcileTenantTest {

    private FileGovernanceRepository repository;
    private S3GovernanceStorage storage;
    private FileGovernanceProperties properties;
    private FileGovernanceStorageMaintenance maintenance;

    @BeforeEach
    void setUp() {
        repository = mock(FileGovernanceRepository.class);
        storage = mock(S3GovernanceStorage.class);
        properties = mock(FileGovernanceProperties.class, Mockito.RETURNS_DEEP_STUBS);
        when(properties.getReconcile().isEnabled()).thenReturn(true);
        when(properties.getReconcile().getBatchSize()).thenReturn(20);
        when(properties.getReconcile().getPrefix()).thenReturn("");
        when(properties.getReconcile().isIncludeTemporaryObjects()).thenReturn(false);
        when(properties.getReconcile().getDefaultTenantId()).thenReturn("default-tenant");
        when(repository.activeTenantExists(anyString())).thenReturn(false);
        when(repository.activeTenantExists("ta")).thenReturn(true);
        maintenance = new FileGovernanceStorageMaintenance(repository, storage, properties);
    }

    @Test
    @DisplayName("ingress 下的 ACTIVE 租户按路径登记，未知租户和普通对象仍用默认租户")
    void shouldRegisterIngressObjectUnderPathTenant() {
        Map<String, String> contextWhenChecked = new LinkedHashMap<>();
        when(repository.existsFileRecordByStoragePath(anyString(), anyString(), anyString()))
                .thenAnswer(invocation -> {
                    contextWhenChecked.put(invocation.getArgument(2), RlsTenantContextHolder.get());
                    return false;
                });
        when(repository.createReconciledFileRecord(any())).thenReturn(11L);
        List<StorageObjectView> objects = List.of(
                object("ingress/ta/ta-customer.csv"),
                object("ingress/ghost/file.csv"),
                object("incoming/orphan.csv"),
                object("uploads/session.csv"),
                object("ingress/ta/marker.csv.done"),
                object("ingress/ta/"));
        when(storage.listReconcilePage(any(), anyInt(), anyBoolean()))
                .thenReturn(new ReconcilePage(new Advance("storage", "", 1L, null, null, 1L, 1L, "FORWARD"), objects));

        maintenance.reconcileObjectStorage();

        ArgumentCaptor<FileGovernanceRepository.ReconciledFileRecordCommand> captor =
                ArgumentCaptor.forClass(FileGovernanceRepository.ReconciledFileRecordCommand.class);
        verify(repository, times(4)).createReconciledFileRecord(captor.capture());
        Map<String, String> registered = new LinkedHashMap<>();
        for (FileGovernanceRepository.ReconciledFileRecordCommand command : captor.getAllValues()) {
            registered.put(command.storage().storagePath(), command.identity().tenantId());
        }
        assertThat(registered)
                .containsEntry("ingress/ta/ta-customer.csv", "ta")
                .containsEntry("ingress/ghost/file.csv", "default-tenant")
                .containsEntry("incoming/orphan.csv", "default-tenant")
                .containsEntry("ingress/ta/", "default-tenant");
        assertThat(contextWhenChecked)
                .containsEntry("ingress/ta/ta-customer.csv", "ta")
                .containsEntry("ingress/ghost/file.csv", "default-tenant")
                .containsEntry("incoming/orphan.csv", "default-tenant");
        assertThat(contextWhenChecked).doesNotContainKeys("uploads/session.csv", "ingress/ta/marker.csv.done");
    }

    @Test
    @DisplayName("默认租户为空时不补录对象")
    void shouldSkipReconcileWhenTenantIsBlank() {
        when(properties.getReconcile().getDefaultTenantId()).thenReturn("");
        when(storage.listReconcilePage(any(), anyInt(), anyBoolean()))
                .thenReturn(new ReconcilePage(
                        new Advance("storage", "", 1L, null, null, 1L, 1L, "FORWARD"),
                        List.of(object("incoming/orphan.csv"))));

        maintenance.reconcileObjectStorage();

        verify(repository, never()).createReconciledFileRecord(any());
    }

    @Test
    @DisplayName("活跃租户查询拒绝空白标识和空计数")
    void shouldRejectBlankTenantAndMissingCount() {
        FileGovernanceMapper mapper = mock(FileGovernanceMapper.class);
        ImportIngressOwnershipIdentity identity = new ImportIngressOwnershipIdentity(
                new KafkaNamespaceProperties(), new StorageBackendProperties(), new FilesystemStorageProperties());
        FileGovernanceRepository real = new FileGovernanceRepository(mapper, identity, new S3StorageProperties());

        assertThat(real.activeTenantExists(" ")).isFalse();
        verify(mapper, never()).countActiveTenant(any(), any());
        when(mapper.countActiveTenant("ghost", TenantStatus.ACTIVE.code())).thenReturn(null);
        assertThat(real.activeTenantExists("ghost")).isFalse();
        when(mapper.countActiveTenant("ta", TenantStatus.ACTIVE.code())).thenReturn(1L);
        assertThat(real.activeTenantExists("ta")).isTrue();
    }

    private static StorageObjectView object(String name) {
        return new StorageObjectView("batch-dev", name, 12L, "etag", Instant.EPOCH);
    }
}
