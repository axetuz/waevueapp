package app.waevue.demo.servers;

import org.json.*;
import java.util.*;
import java.util.regex.*;

/** Names and flags of countries by their ISO codes. */
public final class Countries {
    private Countries() {}

    public static final Locale RU = new Locale("ru");

    /** The country's name in Russian by its ISO code. */
    public static String name(String code) { return new Locale("",code).getDisplayCountry(RU); }

    public static String flag(String code) {
        if (!code.matches("[A-Z]{2}")) return "🌐";
        return new String(new int[]{0x1f1e6+code.charAt(0)-65,0x1f1e6+code.charAt(1)-65},0,2);
    }
}
