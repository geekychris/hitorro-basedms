/*
 * Copyright (c) 2006-2025 Chris Collins
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */
package com.hitorro.basedms.db;

import java.text.SimpleDateFormat;
import java.util.Calendar;

/**
 */
public class MysqlUtil {

    //  Period / Interval on which Metrics are grouped
    public static final String PERIOD_INTERVAL_HOUR = "HOUR";
    public static final String PERIOD_INTERVAL_DAY = "DAY";
    public static final String PERIOD_INTERVAL_WEEK = "WEEK";
    public static final String PERIOD_INTERVAL_MONTH = "MONTH";
    public static final String PERIOD_INTERVAL_QUARTER = "QUARTER";
    public static final String PERIOD_INTERVAL_YEAR = "YEAR";

    //  Date Formatting
    protected static final String DATE_FORMAT_STRING = "yyyy/MM/dd"; //"dd MMM yyyy";
    protected static final String DATE_FORMAT_DISPLAY_STRING = "MMM dd, yyyy";
    protected static SimpleDateFormat DATE_FORMAT = new SimpleDateFormat(DATE_FORMAT_STRING);
    protected static SimpleDateFormat DATE_FORMAT_DISPLAY = new SimpleDateFormat(DATE_FORMAT_DISPLAY_STRING);


    private static final java.util.regex.Pattern DATE_TEXT =
            java.util.regex.Pattern.compile("[0-9]{4}[-/][0-9]{2}[-/][0-9]{2}( [0-9]{2}:[0-9]{2}:[0-9]{2})?");
    private static final java.util.Set<String> PERIODS = java.util.Set.of(PERIOD_INTERVAL_HOUR, PERIOD_INTERVAL_DAY,
            PERIOD_INTERVAL_WEEK, PERIOD_INTERVAL_MONTH, PERIOD_INTERVAL_QUARTER, PERIOD_INTERVAL_YEAR);

    /**
     * These helpers return SQL text, so what goes into it is checked: a date must look like a date and a period must be
     * one of the PERIOD_INTERVAL_ constants. Anything else is rejected, not quoted.
     */
    private static String checkedDate(String d) {
        if (d == null || !DATE_TEXT.matcher(d).matches()) {
            throw new IllegalArgumentException("not a date: " + d);
        }
        return d;
    }

    private static String checkedPeriod(String p) {
        if (p == null || !PERIODS.contains(p.toUpperCase(java.util.Locale.ROOT))) {
            throw new IllegalArgumentException("not a period: " + p);
        }
        return p.toUpperCase(java.util.Locale.ROOT);
    }

    public static final String toTimestamp(String date) {
        return " unix_timestamp('" + checkedDate(date) + "') ";
    }

    public static final String toDateIntervalTimestamp(Calendar dateFrom, String periodType, int periodFrame) {
        return toDateIntervalTimestamp(DATE_FORMAT.format(dateFrom.getTime()), periodType, periodFrame);
    }


    public static final String toDateIntervalTimestamp(String strDateFrom, String periodType, int periodFrame) {
        return " unix_timestamp(" + toDateInterval(strDateFrom, periodType, periodFrame) + ") ";
    }

    /**
     * @param strDateFrom Start Date
     * @param periodType  Period Type
     * @param periodFrame Amount of Period Type frames to add to Start Date
     * @return MySQL SQL statement to add a time period to the specified date
     */
    public static final String toDateInterval(String strDateFrom, String periodType, int periodFrame) {
        return " DATE_ADD('" + checkedDate(strDateFrom) + "', INTERVAL " + periodFrame + " " + checkedPeriod(periodType) + ") ";
    }

    public static final String toDateInterval(Calendar dateFrom, String periodType, int periodFrame) {
        return " DATE_ADD('" + formatCalendar(dateFrom) + "', INTERVAL " + periodFrame + " " + checkedPeriod(periodType) + ") ";
    }


    /**
     * @param calendar java.util.Calendar to be formatted as String
     * @return Calendar's underlying date formatted using the Date Format
     */
    public static final String formatCalendar(Calendar calendar) {
        return DATE_FORMAT.format(calendar.getTime());
    }

    public static final String formatCalendarDisplay(Calendar calendar) {
        return DATE_FORMAT_DISPLAY.format(calendar.getTime());
    }

    /**
     * @param filter Target string being searched
     * @return filter for finding all items like the specified filter
     */
    public static final String filterLikeAll(String filter) {
        return "'%" + filter + "%'";
    }

    /**
     * Use this method if you need SQL to find the first saturday of a week containing the specified date
     * <p/>
     * SELECT '2007/01/05', DATE_SUB('2007/01/05', INTERVAL DATE_FORMAT('2007/01/05', '%w') + 1 DAY) Returns:
     * 2006/12/30
     *
     * @param date String date (e.g. "2007/01/05")
     * @return Date of Saturday for week containing the specified date
     */
    public static final String getFirstDayOfWeek(String date) {
        return "DATE_SUB('" + checkedDate(date) + "', INTERVAL DATE_FORMAT('" + checkedDate(date) + "', '%w') + 1 DAY)";
    }


}
