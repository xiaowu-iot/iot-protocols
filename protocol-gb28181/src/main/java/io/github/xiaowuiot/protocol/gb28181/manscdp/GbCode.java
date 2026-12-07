package io.github.xiaowuiot.protocol.gb28181.manscdp;

/**
 * 20 位国标编码：中心编码 8 位（省 2 + 市 2 + 区县 2 + 基层单位 2）+ 行业编码 2 位 + 类型编码 3 位 + 网络标识 1 位 + 序号 6 位。
 * <p>
 * 只做按位取值，类型码的具体含义以标准附录为准（两版的差异见版本差异清单）。
 * 行政区划目录项的编码只有 2~8 位，不是 20 位。
 */
public final class GbCode {

    private GbCode() {
    }

    public static boolean valid(String id) {
        if (id == null || id.length() != 20) {
            return false;
        }
        for (int i = 0; i < 20; i++) {
            if (!Character.isDigit(id.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    /** 类型编码（第 11~13 位），不是 20 位编码返回 null。 */
    public static String typeCode(String id) {
        return valid(id) ? id.substring(10, 13) : null;
    }

    /** 中心编码（前 8 位） */
    public static String centerCode(String id) {
        return valid(id) ? id.substring(0, 8) : null;
    }

    /** SIP 域：编码前 10 位（中心编码 + 行业编码） */
    public static String domainOf(String id) {
        return id != null && id.length() >= 10 ? id.substring(0, 10) : id;
    }
}
