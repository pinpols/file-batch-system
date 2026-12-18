package io.github.pinpols.batch.console.domain.audit.infrastructure.ai;

/** 向量相似度计算工具（供知识库检索与语义路由共享，避免重复实现）。 */
public final class VectorSimilarity {

    private VectorSimilarity() {}

    public static double cosine(float[] left, float[] right) {
        if (left == null
                || right == null
                || left.length == 0
                || left.length != right.length) { // empty-check: allow - float[] 原始类型数组长度校验
            return 0.0;
        }
        double dot = 0.0;
        double normLeft = 0.0;
        double normRight = 0.0;
        for (int i = 0; i < left.length; i++) {
            dot += (double) left[i] * right[i];
            normLeft += (double) left[i] * left[i];
            normRight += (double) right[i] * right[i];
        }
        if (normLeft == 0.0 || normRight == 0.0) {
            return 0.0;
        }
        return dot / (Math.sqrt(normLeft) * Math.sqrt(normRight));
    }
}
