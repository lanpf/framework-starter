package com.cloud.framework.starter.audit.actuator;

import java.util.regex.Pattern;

final class AuditText {
    private static final String SECRETS =
            "password|passwd|pwd|secret|token|credentials?|authorization|cookie|certificate|密码|令牌|密钥";
    private static final String KEY_PREFIX = "api|private|access|signing|secret";
    private static final Pattern SECRET_FIELD = Pattern.compile(
            SECRETS + "|phone|mobile|email|address|idcard|identitynumber|cardnumber|bankcard|biometric|fingerprint"
                    + "|手机|身份证|银行卡|地址", Pattern.CASE_INSENSITIVE);
    private static final Pattern KEY = Pattern.compile("(?<![a-zA-Z0-9])key\\b|(?:" + KEY_PREFIX + ")key\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern CREDENTIAL = Pattern.compile(
            "(?i)\\bbearer\\s+|-----BEGIN [A-Z ]+-----|(?:" + SECRETS + "|(?:" + KEY_PREFIX
                    + ")[ _-]*key|\\bkey|address|id[_-]?card|bank[_-]?card|地址|身份证号?|银行卡号?)"
                    + "[\\s\"']*[:=：为是]");
    private static final Pattern PHONE = Pattern.compile("(?<!\\d)(1[3-9]\\d)[ -]?\\d{4}[ -]?(\\d{4})(?!\\d)");
    private static final Pattern DOCUMENT = Pattern.compile("(?<!\\d)(\\d{3})\\d{11}(\\d{3}[\\dXx])(?!\\d)");
    private static final Pattern CARD = Pattern.compile("(?<!\\d)(?:\\d[ -]?){9,15}(\\d{4})(?!\\d)");
    private static final Pattern EMAIL = Pattern.compile("(?i)[a-z0-9._%+-]{1,128}@[a-z0-9.-]{1,253}\\.[a-z]{2,63}");

    private AuditText() {}

    static boolean sensitive(String name) {
        String normalized = name.replace("_", "").replace("-", "");
        return SECRET_FIELD.matcher(normalized).find() || KEY.matcher(normalized).find()
                || name.matches(".*(?:[a-z]Key|[_-][Kk]ey)\\b.*");
    }

    static String mask(String value) {
        if (CREDENTIAL.matcher(value).find()) {
            return "***";
        }
        String text = EMAIL.matcher(value).replaceAll("***@***");
        text = DOCUMENT.matcher(text).replaceAll("$1***********$2");
        text = CARD.matcher(text).replaceAll("****$1");
        return PHONE.matcher(text).replaceAll("$1****$2");
    }
}
