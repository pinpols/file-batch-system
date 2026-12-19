package io.github.pinpols.batch.common.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Date;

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

@DisplayName("OpenPGP 加解密工具: 二进制/ASCII Armor 往返、口令校验与篡改拦截")
class OpenPgpCryptoSupportTest {

    private static final char[] PASSPHRASE = "batch-pgp-test-pass".toCharArray();
    private static String armoredPublicKey;
    private static String armoredPrivateKey;

    @BeforeAll
    // 测试密钥对生成使用 Bouncy Castle 1.86 兼容构造器。
    @SuppressWarnings("deprecation")
    static void generateTestKeyRing() throws Exception {
        RSAKeyPairGenerator generator = new RSAKeyPairGenerator();
        generator.init(new RSAKeyGenerationParameters(BigInteger.valueOf(0x10001), new SecureRandom(), 2048, 12));
        Date now = new Date();
        PGPKeyPair masterKey = new BcPGPKeyPair(PGPPublicKey.RSA_GENERAL, generator.generateKeyPair(), now);
        PGPKeyPair encryptSubKey = new BcPGPKeyPair(PGPPublicKey.RSA_ENCRYPT, generator.generateKeyPair(), now);

        PGPKeyRingGenerator ringGenerator = new PGPKeyRingGenerator(
                PGPSignature.POSITIVE_CERTIFICATION,
                masterKey,
                "batch-test@example.com",
                new BcPGPDigestCalculatorProvider().get(HashAlgorithmTags.SHA1),
                null,
                null,
                new BcPGPContentSignerBuilder(masterKey.getPublicKey().getAlgorithm(), HashAlgorithmTags.SHA256),
                new BcPBESecretKeyEncryptorBuilder(
                                PGPEncryptedData.AES_256,
                                new BcPGPDigestCalculatorProvider().get(HashAlgorithmTags.SHA256))
                        .build(PASSPHRASE));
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
    @DisplayName("二进制与 ASCII Armor 模式加解密往返一致")
    void shouldRoundTripBinaryAndArmoredPayload() {
        byte[] plaintext = "id,customer_no,amount\n1,CUST-001,100.50\n".getBytes(StandardCharsets.UTF_8);

        byte[] binaryCipher = OpenPgpCryptoSupport.encrypt(plaintext, armoredPublicKey, false);
        assertThat(binaryCipher).isNotEqualTo(plaintext);
        assertThat(OpenPgpCryptoSupport.decrypt(binaryCipher, armoredPrivateKey, PASSPHRASE))
                .isEqualTo(plaintext);

        byte[] armoredCipher = OpenPgpCryptoSupport.encrypt(plaintext, armoredPublicKey, true);
        assertThat(new String(armoredCipher, StandardCharsets.UTF_8)).contains("-----BEGIN PGP MESSAGE-----");
        assertThat(OpenPgpCryptoSupport.decrypt(armoredCipher, armoredPrivateKey, PASSPHRASE))
                .isEqualTo(plaintext);
    }

    @Test
    @DisplayName("口令错误时拒绝解密")
    void shouldFail_whenPassphraseIsWrong() {
        byte[] cipher =
                OpenPgpCryptoSupport.encrypt("secret".getBytes(StandardCharsets.UTF_8), armoredPublicKey, false);
        assertThatThrownBy(() -> OpenPgpCryptoSupport.decrypt(cipher, armoredPrivateKey, "wrong-pass".toCharArray()))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("密文被篡改时完整性校验失败")
    void shouldFail_whenCiphertextIsTampered() {
        byte[] cipher = OpenPgpCryptoSupport.encrypt(
                "sensitive-settlement-row".getBytes(StandardCharsets.UTF_8), armoredPublicKey, false);
        cipher[cipher.length - 5] ^= 0x55;
        assertThatThrownBy(() -> OpenPgpCryptoSupport.decrypt(cipher, armoredPrivateKey, PASSPHRASE))
                .isInstanceOf(RuntimeException.class);
    }

    @Test
    @DisplayName("空明文/空密文与缺失或非法密钥时明确报错")
    void shouldRejectInvalidInputsAndKeys() {
        assertThatThrownBy(() -> OpenPgpCryptoSupport.encrypt(null, armoredPublicKey, false))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> OpenPgpCryptoSupport.encrypt("a".getBytes(StandardCharsets.UTF_8), " ", false))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> OpenPgpCryptoSupport.encrypt("a".getBytes(StandardCharsets.UTF_8), "not-a-key", false))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> OpenPgpCryptoSupport.decrypt(new byte[0], armoredPrivateKey, PASSPHRASE))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> OpenPgpCryptoSupport.decrypt(new byte[] {1, 2, 3}, " ", PASSPHRASE))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> OpenPgpCryptoSupport.decrypt(new byte[] {1, 2, 3}, armoredPrivateKey, PASSPHRASE))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("R3: 流式加解密支持大文件往返且无需整文件读入内存（二进制与 ASCII Armor）")
    void shouldStreamEncryptAndDecryptLargePayloadInBothFormats() throws Exception {
        byte[] largePayload = new byte[2 * 1024 * 1024];
        for (int i = 0; i < largePayload.length; i++) {
            largePayload[i] = (byte) (i * 31 + 7);
        }

        for (boolean armor : new boolean[] {false, true}) {
            ByteArrayOutputStream cipherOut = new ByteArrayOutputStream();
            OpenPgpCryptoSupport.encryptStream(
                    new ByteArrayInputStream(largePayload), cipherOut, armoredPublicKey, armor, "large-export.csv");

            ByteArrayOutputStream plainOut = new ByteArrayOutputStream();
            OpenPgpCryptoSupport.decryptStream(
                    new ByteArrayInputStream(cipherOut.toByteArray()), plainOut, armoredPrivateKey, PASSPHRASE);

            assertThat(plainOut.toByteArray()).isEqualTo(largePayload);
        }
    }
}
