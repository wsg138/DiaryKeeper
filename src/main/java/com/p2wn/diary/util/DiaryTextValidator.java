package com.p2wn.diary.util;

public final class DiaryTextValidator {

    private DiaryTextValidator() {
    }

    public static boolean isAsciiOnly(String text) {
        if (text == null) {
            return true;
        }

        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == '\n' || ch == '\r' || ch == '\t') {
                continue;
            }
            if (ch < 0x20 || ch > 0x7E) {
                return false;
            }
        }

        return true;
    }

    public static boolean isAllowedBookText(String text) {
        return isAllowedBookText(text, true);
    }

    public static boolean isAllowedBookText(String text, boolean asciiOnly) {
        if (asciiOnly) {
            return isAsciiOnly(text);
        }
        if (text == null) {
            return true;
        }

        for (int i = 0; i < text.length();) {
            int codePoint = text.codePointAt(i);
            if (codePoint != '\n' && codePoint != '\r' && codePoint != '\t'
                    && (Character.isISOControl(codePoint)
                        || (codePoint >= Character.MIN_SURROGATE && codePoint <= Character.MAX_SURROGATE))) {
                return false;
            }
            i += Character.charCount(codePoint);
        }
        return true;
    }
}
