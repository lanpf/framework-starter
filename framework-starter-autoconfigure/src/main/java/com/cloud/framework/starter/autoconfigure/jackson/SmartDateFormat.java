package com.cloud.framework.starter.autoconfigure.jackson;

import org.springframework.lang.NonNull;
import org.springframework.util.StringUtils;

import java.io.Serial;
import java.text.DateFormat;
import java.text.ParsePosition;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class SmartDateFormat extends SimpleDateFormat {
    @Serial
    private static final long serialVersionUID = 1L;

    private static final Pattern SHORT_FRACTION = Pattern.compile(":\\d{1,2}\\.(\\d{1,2})(?=$|Z|[+-])");

    private DateFormat dateFormat;

    public SmartDateFormat(DateFormat dateFormat, String pattern) {
        super(pattern);
        this.dateFormat = dateFormat;
    }

    @Override
    public Date parse(@NonNull String text, @NonNull ParsePosition pos) {
        int start = pos.getIndex();
        if (!StringUtils.hasText(text) || start < 0 || start >= text.length()) {
            pos.setErrorIndex(start);
            return null;
        }
        String source = text.substring(start);
        SmartDateTimePattern matched = SmartDateTimePattern.match(source);
        String configured = toPattern().contains("ss.SSS") ? padFraction(source) : source;
        ParsePosition attempt = new ParsePosition(0);
        Date result = super.parse(configured, attempt);
        // SimpleDateFormat accepts a date prefix even when the input still contains a time.
        if (result == null || attempt.getIndex() != configured.length()) {
            result = parseCompatible(source, matched);
        }
        if (result == null) {
            pos.setErrorIndex(start + Math.max(0, attempt.getErrorIndex()));
        } else {
            pos.setIndex(text.length());
            pos.setErrorIndex(-1);
        }
        return result;
    }

    private Date parseCompatible(String source, SmartDateTimePattern matched) {
        if (matched != null) {
            SimpleDateFormat smart = new SimpleDateFormat(matched.getDateTimePattern());
            smart.setTimeZone(getTimeZone());
            smart.setLenient(isLenient());
            return smart.parse(matched.normalize(padFraction(source)), new ParsePosition(0));
        }
        return dateFormat == null ? null : dateFormat.parse(source, new ParsePosition(0));
    }

    private static String padFraction(String text) {
        Matcher fraction = SHORT_FRACTION.matcher(text);
        if (!fraction.find()) {
            return text;
        }
        int end = fraction.end();
        return text.substring(0, end) + "0".repeat(3 - fraction.group(1).length()) + text.substring(end);
    }

    @Override
    public void setTimeZone(TimeZone zone) {
        if (this.dateFormat != null) {
            this.dateFormat.setTimeZone(zone);
        }
        super.setTimeZone(zone);
    }

    @Override
    public void setLenient(boolean lenient) {
        if (this.dateFormat != null) {
            this.dateFormat.setLenient(lenient);
        }
        super.setLenient(lenient);
    }

    @Override
    public Object clone() {
        SmartDateFormat smartDateFormat = (SmartDateFormat) super.clone();
        if (this.dateFormat != null) {
            smartDateFormat.dateFormat = (DateFormat) this.dateFormat.clone();
        }
        return smartDateFormat;
    }

}
