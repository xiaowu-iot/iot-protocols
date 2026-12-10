package io.github.xiaowuiot.protocol.hj212.server;

/**
 * 密钥变化通知（2025 版）。平台下发 1014 设置新密钥，现场机回 9012 执行成功后回调，由业务层把新密钥落库，
 * 并调整 {@link io.github.xiaowuiot.protocol.hj212.codec.Hj212Codecs.KeyLookup#keys(String)} 的新旧顺序
 * （新密钥放第一位，旧密钥留一段过渡期）。库本身不保存密钥
 */
@FunctionalInterface
public interface Hj212KeyEvents {

    /**
     * @param mn           数采仪入网编码
     * @param newKey       新密钥，16 个字符（报文里的 NewSK）
     * @param skCreateTime 密钥生成时间（报文里的 SKCreateTime）
     */
    void onKeyChanged(String mn, String newKey, String skCreateTime);
}
