package io.github.pinpols.batch.common.security;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Date;
import java.util.Iterator;

import org.bouncycastle.bcpg.ArmoredOutputStream;
import org.bouncycastle.bcpg.SymmetricKeyAlgorithmTags;
import org.bouncycastle.openpgp.PGPCompressedData;
import org.bouncycastle.openpgp.PGPEncryptedData;
import org.bouncycastle.openpgp.PGPEncryptedDataGenerator;
import org.bouncycastle.openpgp.PGPEncryptedDataList;
import org.bouncycastle.openpgp.PGPException;
import org.bouncycastle.openpgp.PGPKeyPair;
import org.bouncycastle.openpgp.PGPLiteralData;
import org.bouncycastle.openpgp.PGPLiteralDataGenerator;
import org.bouncycastle.openpgp.PGPPrivateKey;
import org.bouncycastle.openpgp.PGPPublicKey;
import org.bouncycastle.openpgp.PGPPublicKeyEncryptedData;
import org.bouncycastle.openpgp.PGPPublicKeyRing;
import org.bouncycastle.openpgp.PGPPublicKeyRingCollection;
import org.bouncycastle.openpgp.PGPSecretKey;
import org.bouncycastle.openpgp.PGPSecretKeyRingCollection;
import org.bouncycastle.openpgp.PGPUtil;
import org.bouncycastle.openpgp.jcajce.JcaPGPObjectFactory;
import org.bouncycastle.openpgp.operator.bc.BcKeyFingerprintCalculator;
import org.bouncycastle.openpgp.operator.bc.BcPBESecretKeyDecryptorBuilder;
import org.bouncycastle.openpgp.operator.bc.BcPGPDataEncryptorBuilder;
import org.bouncycastle.openpgp.operator.bc.BcPGPDigestCalculatorProvider;
import org.bouncycastle.openpgp.operator.bc.BcPublicKeyDataDecryptorFactory;
import org.bouncycastle.openpgp.operator.bc.BcPublicKeyKeyEncryptionMethodGenerator;

import io.github.pinpols.batch.common.utils.EmptyValues;

/**
 * 标准 OpenPGP 文件加解密工具（BIZ-20261113-01）。
 *
 * <p>基于 Bouncy Castle {@code bcpg-jdk18on}：出站采用 AES-256 + 完整性保护包（MDC），支持二进制或 ASCII Armor 输出；
 * 入站自动识别 ASCII Armor 与二进制格式，解密压缩/字面量数据包并强制校验完整性包，防止篡改密文静默放行。
 */
public final class OpenPgpCryptoSupport {

    private static final int BUFFER_SIZE = 16 * 1024;
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private OpenPgpCryptoSupport() {}

    /** 使用 OpenPGP 公钥（ASCII Armor）加密字节数组。 */
    public static byte[] encrypt(byte[] plaintext, String armoredPublicKey, boolean armor) {
        if (plaintext == null) {
            throw new IllegalArgumentException("plaintext must not be null");
        }
        ByteArrayOutputStream encryptedBuffer = new ByteArrayOutputStream();
        encryptStream(
                new ByteArrayInputStream(plaintext), encryptedBuffer, armoredPublicKey, armor, PGPLiteralData.CONSOLE);
        return encryptedBuffer.toByteArray();
    }

    /**
     * 流式 OpenPGP 加密（恒定缓冲区内存占用，避免大文件整包读入堆内存）。
     *
     * <p>不关闭调用方传入的 {@code plaintextIn} 与 {@code ciphertextOut}；若启用 ASCII Armor，仅关闭内部
     * {@link ArmoredOutputStream} 以刷新尾部校验块。
     */
    public static void encryptStream(
            InputStream plaintextIn,
            OutputStream ciphertextOut,
            String armoredPublicKey,
            boolean armor,
            String fileName) {
        if (plaintextIn == null) {
            throw new IllegalArgumentException("plaintextIn must not be null");
        }
        if (ciphertextOut == null) {
            throw new IllegalArgumentException("ciphertextOut must not be null");
        }
        if (!EmptyValues.hasText(armoredPublicKey)) {
            throw new IllegalArgumentException("pgpPublicKey is required for PGP encryption");
        }
        String effectiveName = EmptyValues.hasText(fileName) ? fileName.trim() : PGPLiteralData.CONSOLE;
        try {
            PGPPublicKey encryptionKey = readEncryptionPublicKey(armoredPublicKey);
            OutputStream targetOut = armor ? new ArmoredOutputStream(ciphertextOut) : ciphertextOut;

            BcPGPDataEncryptorBuilder encryptorBuilder = new BcPGPDataEncryptorBuilder(
                            SymmetricKeyAlgorithmTags.AES_256)
                    .setWithIntegrityPacket(true)
                    .setSecureRandom(SECURE_RANDOM);
            PGPEncryptedDataGenerator generator = new PGPEncryptedDataGenerator(encryptorBuilder);
            generator.addMethod(new BcPublicKeyKeyEncryptionMethodGenerator(encryptionKey));

            PGPLiteralDataGenerator literalGenerator = new PGPLiteralDataGenerator();
            try (OutputStream cipherOut = generator.open(targetOut, new byte[BUFFER_SIZE]);
                    OutputStream literalOut = literalGenerator.open(
                            cipherOut, PGPLiteralData.BINARY, effectiveName, new Date(), new byte[BUFFER_SIZE])) {
                byte[] buffer = new byte[BUFFER_SIZE];
                int read;
                while ((read = plaintextIn.read(buffer)) >= 0) {
                    if (read > 0) {
                        literalOut.write(buffer, 0, read);
                    }
                }
            } finally {
                if (armor) {
                    targetOut.close();
                }
            }
        } catch (PGPException | IOException ex) {
            throw new IllegalStateException("PGP encryption failed: " + ex.getMessage(), ex);
        }
    }

    /** 使用 OpenPGP 私钥（ASCII Armor）及可选口令解密字节数组（自动识别二进制或 ASCII Armor）。 */
    public static byte[] decrypt(byte[] ciphertext, String armoredPrivateKey, char[] passphrase) {
        if (EmptyValues.isEmpty(ciphertext)) {
            throw new IllegalArgumentException("ciphertext must not be empty");
        }
        ByteArrayOutputStream plaintextOut = new ByteArrayOutputStream();
        decryptStream(new ByteArrayInputStream(ciphertext), plaintextOut, armoredPrivateKey, passphrase);
        return plaintextOut.toByteArray();
    }

    /** 流式 OpenPGP 解密（自动识别二进制或 ASCII Armor，强制校验完整性保护包 MDC）。 */
    public static void decryptStream(
            InputStream ciphertextIn, OutputStream plaintextOut, String armoredPrivateKey, char[] passphrase) {
        if (ciphertextIn == null) {
            throw new IllegalArgumentException("ciphertextIn must not be null");
        }
        if (plaintextOut == null) {
            throw new IllegalArgumentException("plaintextOut must not be null");
        }
        if (!EmptyValues.hasText(armoredPrivateKey)) {
            throw new IllegalArgumentException("pgpPrivateKey is required for PGP decryption");
        }
        char[] effectivePassphrase = passphrase == null ? new char[0] : passphrase;
        try (InputStream decodedIn = PGPUtil.getDecoderStream(ciphertextIn)) {
            JcaPGPObjectFactory pgpFactory = new JcaPGPObjectFactory(decodedIn);
            Object first = pgpFactory.nextObject();
            PGPEncryptedDataList encryptedList =
                    first instanceof PGPEncryptedDataList list ? list : (PGPEncryptedDataList) pgpFactory.nextObject();
            if (encryptedList == null) {
                throw new IllegalArgumentException("input does not contain a valid OpenPGP encrypted packet");
            }

            PGPSecretKeyRingCollection secretRings = loadSecretKeyRings(armoredPrivateKey);
            PGPKeyPair decryptKeyPair = null;
            PGPPublicKeyEncryptedData matchedData = null;

            Iterator<PGPEncryptedData> iterator = encryptedList.getEncryptedDataObjects();
            while (iterator.hasNext() && decryptKeyPair == null) {
                PGPEncryptedData item = iterator.next();
                if (item instanceof PGPPublicKeyEncryptedData pubData) {
                    PGPSecretKey secretKey =
                            secretRings.getSecretKey(pubData.getKeyIdentifier().getKeyId());
                    if (secretKey != null) {
                        PGPPrivateKey privateKey = secretKey.extractPrivateKey(
                                new BcPBESecretKeyDecryptorBuilder(new BcPGPDigestCalculatorProvider())
                                        .build(effectivePassphrase));
                        decryptKeyPair = new PGPKeyPair(secretKey.getPublicKey(), privateKey);
                        matchedData = pubData;
                    }
                }
            }
            if (decryptKeyPair == null || matchedData == null) {
                throw new IllegalArgumentException("no matching PGP private key found for encrypted payload");
            }

            try (InputStream clearStream =
                    matchedData.getDataStream(new BcPublicKeyDataDecryptorFactory(decryptKeyPair))) {
                extractPlaintextToStream(clearStream, plaintextOut);
            }
            if (matchedData.isIntegrityProtected() && !matchedData.verify()) {
                throw new IllegalStateException("PGP integrity check failed (MDC mismatch)");
            }
        } catch (IllegalArgumentException | IllegalStateException ex) {
            throw ex;
        } catch (PGPException | IOException ex) {
            throw new IllegalStateException("PGP decryption failed: " + ex.getMessage(), ex);
        }
    }

    private static void extractPlaintextToStream(InputStream clearStream, OutputStream out)
            throws IOException, PGPException {
        JcaPGPObjectFactory plainFactory = new JcaPGPObjectFactory(clearStream);
        Object message = plainFactory.nextObject();
        if (message instanceof PGPCompressedData compressed) {
            JcaPGPObjectFactory compressedFactory = new JcaPGPObjectFactory(compressed.getDataStream());
            message = compressedFactory.nextObject();
        }
        if (message instanceof PGPLiteralData literal) {
            try (InputStream dataIn = literal.getInputStream()) {
                byte[] buffer = new byte[BUFFER_SIZE];
                int read;
                while ((read = dataIn.read(buffer)) >= 0) {
                    if (read > 0) {
                        out.write(buffer, 0, read);
                    }
                }
                return;
            }
        }
        throw new IllegalArgumentException("unsupported OpenPGP inner packet: "
                + (message == null ? "null" : message.getClass().getSimpleName()));
    }

    private static PGPPublicKey readEncryptionPublicKey(String armoredPublicKey) throws IOException, PGPException {
        try (InputStream in =
                PGPUtil.getDecoderStream(new ByteArrayInputStream(armoredPublicKey.getBytes(StandardCharsets.UTF_8)))) {
            PGPPublicKeyRingCollection rings = new PGPPublicKeyRingCollection(in, new BcKeyFingerprintCalculator());
            Iterator<PGPPublicKeyRing> ringIt = rings.getKeyRings();
            while (ringIt.hasNext()) {
                Iterator<PGPPublicKey> keyIt = ringIt.next().getPublicKeys();
                while (keyIt.hasNext()) {
                    PGPPublicKey key = keyIt.next();
                    if (key.isEncryptionKey()) {
                        return key;
                    }
                }
            }
        }
        throw new IllegalArgumentException("no encryption-capable key found in pgpPublicKey");
    }

    private static PGPSecretKeyRingCollection loadSecretKeyRings(String armoredPrivateKey)
            throws IOException, PGPException {
        try (InputStream in = PGPUtil.getDecoderStream(
                new ByteArrayInputStream(armoredPrivateKey.getBytes(StandardCharsets.UTF_8)))) {
            return new PGPSecretKeyRingCollection(in, new BcKeyFingerprintCalculator());
        }
    }
}
