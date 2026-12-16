package io.github.pinpols.batch.worker.imports.preprocess;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Date;
import java.util.List;
import java.util.Map;

import org.bouncycastle.bcpg.ArmoredOutputStream;
import org.bouncycastle.bcpg.HashAlgorithmTags;
import org.bouncycastle.crypto.generators.RSAKeyPairGenerator;
import org.bouncycastle.crypto.params.RSAKeyGenerationParameters;
import org.bouncycastle.openpgp.PGPEncryptedData;
import org.bouncycastle.openpgp.PGPKeyPair;
import org.bouncycastle.openpgp.PGPKeyRingGenerator;
import org.bouncycastle.openpgp.PGPPublicKey;
import org.bouncycastle.openpgp.PGPSignature;
import org.bouncycastle.openpgp.operator.bc.BcPBESecretKeyEncryptorBuilder;
import org.bouncycastle.openpgp.operator.bc.BcPGPContentSignerBuilder;
import org.bouncycastle.openpgp.operator.bc.BcPGPDigestCalculatorProvider;
import org.bouncycastle.openpgp.operator.bc.BcPGPKeyPair;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.github.pinpols.batch.common.security.OpenPgpCryptoSupport;
import io.github.pinpols.batch.worker.imports.domain.ImportPayload;

@DisplayName("导入预处理管道 PGP 解密: 隐式推导、显式流水线、bypass 透传与缺密钥拒收")
class ImportPreprocessPipelinePgpTest {

    private static final String PASSPHRASE = "import-pgp-pass";
    private static String armoredPublicKey;
    private static String armoredPrivateKey;

    @BeforeAll
    // 测试密钥对生成使用 Bouncy Castle 1.86 兼容构造器。
    @SuppressWarnings("deprecation")
    static void generateKeyPair() throws Exception {
        RSAKeyPairGenerator generator = new RSAKeyPairGenerator();
        generator.init(new RSAKeyGenerationParameters(BigInteger.valueOf(0x10001), new SecureRandom(), 2048, 12));
        Date now = new Date();
        PGPKeyPair masterKey = new BcPGPKeyPair(PGPPublicKey.RSA_GENERAL, generator.generateKeyPair(), now);
        PGPKeyPair encryptSubKey = new BcPGPKeyPair(PGPPublicKey.RSA_ENCRYPT, generator.generateKeyPair(), now);

        PGPKeyRingGenerator ringGenerator = new PGPKeyRingGenerator(
                PGPSignature.POSITIVE_CERTIFICATION,
                masterKey,
                "import-pgp@example.com",
                new BcPGPDigestCalculatorProvider().get(HashAlgorithmTags.SHA1),
                null,
                null,
                new BcPGPContentSignerBuilder(masterKey.getPublicKey().getAlgorithm(), HashAlgorithmTags.SHA256),
                new BcPBESecretKeyEncryptorBuilder(
                                PGPEncryptedData.AES_256,
                                new BcPGPDigestCalculatorProvider().get(HashAlgorithmTags.SHA256))
                        .build(PASSPHRASE.toCharArray()));
        ringGenerator.addSubKey(encryptSubKey);

        ByteArrayOutputStream pubOut = new ByteArrayOutputStream();
        try (ArmoredOutputStream armored = new ArmoredOutputStream(pubOut)) {
            ringGenerator.generatePublicKeyRing().encode(armored);
        }
        armoredPublicKey = pubOut.toString(StandardCharsets.UTF_8);

        ByteArrayOutputStream secOut = new ByteArrayOutputStream();
        try (ArmoredOutputStream armored = new ArmoredOutputStream(secOut)) {
            ringGenerator.generateSecretKeyRing().encode(armored);
        }
        armoredPrivateKey = secOut.toString(StandardCharsets.UTF_8);
    }

    @Test
    @DisplayName("模板配置 encrypt_type=PGP 时隐式推导 PGP_DECRYPT 并还原明文")
    void shouldDecryptImplicitly_whenTemplateEncryptTypeIsPgp() {
        byte[] plaintext = "cust_no,amount\nC100,99.50\n".getBytes(StandardCharsets.UTF_8);
        byte[] encrypted = OpenPgpCryptoSupport.encrypt(plaintext, armoredPublicKey, true);

        ImportPayload payload = payloadWithMetadata(Map.of(
                "decryptPgpPrivateKey", armoredPrivateKey,
                "decryptPgpPassphrase", PASSPHRASE));
        Map<String, Object> template = Map.of("encrypt_type", "PGP", "checksum_type", "NONE");

        byte[] result = ImportPreprocessPipeline.run(encrypted, payload, template, false);
        assertThat(result).isEqualTo(plaintext);
    }

    @Test
    @DisplayName("显式 preprocess_pipeline 配置 PGP_DECRYPT 步骤时正常解密")
    void shouldDecryptExplicitPipelineStep() {
        byte[] plaintext = "row1\nrow2\n".getBytes(StandardCharsets.UTF_8);
        byte[] encrypted = OpenPgpCryptoSupport.encrypt(plaintext, armoredPublicKey, false);

        Map<String, Object> template = Map.of(
                "checksum_type",
                "NONE",
                "preprocess_pipeline",
                List.of(Map.of(
                        "type", "PGP_DECRYPT",
                        "pgpPrivateKey", armoredPrivateKey,
                        "pgpPassphrase", PASSPHRASE)));

        byte[] result = ImportPreprocessPipeline.run(encrypted, ImportPayload.empty(), template, false);
        assertThat(result).isEqualTo(plaintext);
    }

    @Test
    @DisplayName("缺少私钥时抛出 IMPORT_PREPROCESS_PGP_KEY_MISSING")
    void shouldFailWithKeyMissingCode_whenPrivateKeyAbsent() {
        byte[] encrypted =
                OpenPgpCryptoSupport.encrypt("hello".getBytes(StandardCharsets.UTF_8), armoredPublicKey, false);
        Map<String, Object> template = Map.of("encrypt_type", "PGP", "checksum_type", "NONE");

        assertThatThrownBy(() -> ImportPreprocessPipeline.run(encrypted, ImportPayload.empty(), template, false))
                .isInstanceOf(ImportPreprocessException.class)
                .hasMessageContaining("pgpPrivateKey");
    }

    @Test
    @DisplayName("bypassMode=true 时跳过 PGP 解密原样透传")
    void shouldPassThrough_whenBypassModeEnabled() {
        byte[] raw = "plain-in-bypass".getBytes(StandardCharsets.UTF_8);
        Map<String, Object> template = Map.of("encrypt_type", "PGP", "checksum_type", "NONE");

        byte[] result = ImportPreprocessPipeline.run(raw, ImportPayload.empty(), template, true);
        assertThat(result).isEqualTo(raw);
    }

    private static ImportPayload payloadWithMetadata(Map<String, Object> metadata) {
        return new ImportPayload(
                null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, metadata);
    }
}
