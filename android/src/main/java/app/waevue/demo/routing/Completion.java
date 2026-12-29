package app.waevue.demo.routing;

import app.waevue.demo.servers.Countries;
import java.util.*;
import java.util.function.Supplier;

/** What the rule being typed may become: prefixes, lists of sites, countries and attributes. */
final class Completion {
    static final class Hint {
        /** The text of the field after the choice. */
        final String text, detail;
        /** A flag, or "" . */
        final String flag;
        /** The rule is not finished yet: the hints go on. */
        final boolean open;

        Hint(String text, String detail, String flag, boolean open) {
            this.text = text;
            this.detail = detail;
            this.flag = flag;
            this.open = open;
        }
    }

    private static final String[][] PREFIXES = {
        {"geosite:", "Готовый список сайтов: реклама, соцсети, сервисы"}, {"geoip:", "Все адреса страны"},
        {"domain:", "Домен и его поддомены"}, {"full:", "Только этот домен"},
        {"keyword:", "Слово в имени сайта"}, {"regexp:", "Регулярное выражение"}};

    final List<Hint> hints = new ArrayList<>();
    // Up to 1800 may fit. Only those that are shown are made.
    private final List<Supplier<Hint>> found = new ArrayList<>();
    /** How many more fit the text. */
    int more;

    /** index: null while the lists are being read. */
    static Completion of(String typed, GeoIndex index, int limit) {
        Completion result = new Completion();
        String text = typed.trim().toLowerCase(Locale.ROOT);
        if (text.matches("[0-9.:/]+") || text.contains("://")) return result;
        int colon = text.indexOf(':');
        String kind = colon < 0 ? "" : text.substring(0, colon), value = text.substring(colon + 1);
        if (colon < 0) {
            for (String[] prefix : PREFIXES) if (prefix[0].startsWith(text)) result.found.add(() -> new Hint(prefix[0], prefix[1], "", true));
            if (index != null && text.length() > 1) result.everywhere(text, index);
        } else if (index != null && kind.equals("geosite")) {
            if (value.contains("@")) result.attributes(value, index);
            else result.categories(index.sites, value, "");
        } else if (index != null && kind.equals("geoip")) {
            boolean except = value.startsWith("!");
            result.categories(index.countries, except ? value.substring(1) : value, except ? "!" : "");
        }
        for (Supplier<Hint> hint : result.found.subList(0, Math.min(limit, result.found.size()))) result.hints.add(hint.get());
        result.more = result.found.size() - result.hints.size();
        // The only hint that is already there says nothing new.
        if (result.found.size() == 1 && result.hints.get(0).text.equals(text)) result.hints.clear();
        return result;
    }

    // Without a prefix: «россия», «telegram» or a site such as youtube.com find their lists.
    private void everywhere(String text, GeoIndex index) {
        String[] labels = text.split("\\.", -1);
        if (labels.length > 1) {
            GeoIndex.Category site = index.find(false, labels[labels.length - 2]);
            if (site != null) found.add(() -> hint(site, ""));
            return;
        }
        int prefixes = found.size();
        categories(index.countries, text, "");
        // Two letters are a country, longer words are more often a service.
        if (text.length() == 2) {
            categories(index.sites, text, "");
            return;
        }
        List<Supplier<Hint>> late = found.subList(prefixes, found.size());
        List<Supplier<Hint>> countries = new ArrayList<>(late.subList(0, Math.min(3, late.size())));
        late.clear();
        categories(index.sites, text, "");
        found.addAll(Math.min(prefixes + 3, found.size()), countries);
    }

    @SuppressWarnings("unchecked")
    private void categories(List<GeoIndex.Category> list, String text, String sign) {
        // Inside a rank the list keeps its own order: the known categories first.
        List<GeoIndex.Category>[] ranks = new List[5];
        for (GeoIndex.Category category : list) {
            int rank = text.isEmpty() ? 1 : rank(category, text);
            if (rank < 0) continue;
            if (ranks[rank] == null) ranks[rank] = new ArrayList<>();
            ranks[rank].add(category);
        }
        for (List<GeoIndex.Category> rank : ranks) if (rank != null) for (GeoIndex.Category category : rank) {
            found.add(() -> hint(category, sign));
            if (category.code.equals(text)) for (String key : category.attributes)
                found.add(() -> new Hint(category.rule() + "@" + key, GeoIndex.attribute(key), "", false));
        }
    }

    /** 0 is the best match, -1 is none. */
    private static int rank(GeoIndex.Category category, String text) {
        String title = category.search;
        if (category.code.equals(text)) return 0;
        // A country is asked for by its name, a list by its code.
        boolean named = title.startsWith(text), coded = category.code.startsWith(text);
        if (named || coded) return (category.ip ? named : coded) ? 1 : 2;
        if (title.contains(" " + text) || category.code.contains("-" + text)) return 3;
        return category.code.contains(text) || title.contains(text) ? 4 : -1;
    }

    private static Hint hint(GeoIndex.Category category, String sign) {
        String size = GeoIndex.size(category), title = category.title;
        String flag = category.ip && category.code.length() == 2 ? Countries.flag(category.code.toUpperCase(Locale.ROOT)) : "";
        if (!sign.isEmpty()) title = "Все, кроме: " + title;
        String text = (category.ip ? "geoip:" + sign : "geosite:") + category.code;
        return new Hint(text, title.isEmpty() ? size : title + " · " + size, flag, false);
    }

    private void attributes(String value, GeoIndex index) {
        int last = value.lastIndexOf('@');
        String before = value.substring(0, last), typed = value.substring(last + 1);
        List<String> parts = Arrays.asList(before.split("@"));
        GeoIndex.Category category = index.find(false, parts.get(0));
        if (category == null) return;
        for (String key : category.attributes) if (key.startsWith(typed) && !parts.subList(1, parts.size()).contains(key))
            found.add(() -> new Hint("geosite:" + before + "@" + key, GeoIndex.attribute(key), "", false));
    }
}
