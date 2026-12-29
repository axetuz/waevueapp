package app.waevue.demo.routing;

import app.waevue.demo.Engine;
import app.waevue.demo.servers.Countries;
import app.waevue.demo.storage.GeoFiles;
import app.waevue.demo.storage.Work;
import android.content.Context;
import java.util.*;
import java.util.function.Consumer;

/** The categories of geoip.dat and geosite.dat: what the hints offer and what a rule may name. */
public final class GeoIndex {
    static final class Category {
        final boolean ip;
        final String code, title;
        /** The title for the search. */
        final String search;
        final int count;
        final List<String> attributes;

        Category(boolean ip, String code, int count, List<String> attributes) {
            this.ip = ip;
            this.code = code;
            this.count = count;
            this.attributes = attributes;
            title = title(ip, code);
            search = title.toLowerCase(Locale.ROOT);
        }

        String rule() { return (ip ? "geoip:" : "geosite:") + code; }
    }

    private static final Map<String,String> SITES = new LinkedHashMap<>(), ATTRIBUTES = new HashMap<>();
    static {
        // The best known lists, the most useful first: an empty search shows them in this order.
        String[] names = {
            "category-ads-all", "Реклама и трекеры", "category-ru", "Сайты России", "category-gov-ru", "Госсайты России",
            "category-bank-ru", "Банки России", "category-media-ru", "СМИ России", "google", "Google", "youtube", "YouTube",
            "telegram", "Телеграм", "whatsapp", "WhatsApp, Ватсап", "instagram", "Инстаграм", "facebook", "Фейсбук",
            "twitter", "Твиттер", "x", "X, Твиттер", "tiktok", "ТикТок", "discord", "Дискорд", "openai", "OpenAI, ChatGPT",
            "anthropic", "Anthropic, Claude", "category-ai-!cn", "Нейросети", "netflix", "Нетфликс", "spotify", "Спотифай",
            "twitch", "Твич", "steam", "Стим", "category-games", "Игры", "category-social-media-!cn", "Социальные сети",
            "category-communication", "Мессенджеры и звонки", "category-entertainment", "Развлечения, видео и музыка",
            "category-porn", "Сайты для взрослых", "category-finance", "Финансы", "category-cryptocurrency", "Криптовалюты",
            "category-dev", "Для разработчиков", "category-ecommerce", "Магазины", "category-public-tracker", "Торрент-трекеры",
            "category-speedtest", "Проверка скорости", "category-vpnservices", "VPN-сервисы", "category-ip-geo-detect", "Определение страны по IP",
            "github", "GitHub", "microsoft", "Microsoft, Windows", "apple", "Apple, iCloud", "amazon", "Amazon", "cloudflare", "Cloudflare",
            "yandex", "Яндекс", "vk", "ВКонтакте", "mailru", "Mail.ru", "ozon", "Озон", "wildberries", "Вайлдберриз", "avito", "Авито",
            "sberbank", "Сбербанк", "kinopoisk", "Кинопоиск", "tld-ru", "Домены .ru, .рф, .su", "private", "Локальные имена",
            "cn", "Китай", "geolocation-cn", "Сайты Китая", "geolocation-!cn", "Всё, кроме Китая"};
        for (int i = 0; i < names.length; i += 2) SITES.put(names[i], names[i + 1]);
        ATTRIBUTES.put("ads", "только реклама");
        ATTRIBUTES.put("telemetry", "только сбор данных");
        ATTRIBUTES.put("cn", "только доступное из Китая");
        ATTRIBUTES.put("!cn", "только недоступное из Китая");
    }
    private static final List<String> COUNTRIES = Arrays.asList("private", "ru", "ua", "by", "kz", "us", "de", "nl", "fi", "gb", "fr", "tr", "cn");

    private static volatile GeoIndex loaded;
    final List<Category> sites = new ArrayList<>(), countries = new ArrayList<>();
    private final Map<String,Category> all = new HashMap<>();

    private GeoIndex() {}

    static GeoIndex get() { return loaded; }

    /** Reads the lists once, in the background. The answer comes on the main thread; null when they cannot be read. */
    public static void load(Context context, Consumer<GeoIndex> done) {
        if (loaded != null) { done.accept(loaded); return; }
        Context app = context.getApplicationContext();
        new Thread(() -> {
            synchronized (GeoIndex.class) {
                if (loaded == null) try { loaded = parse(Engine.text(Engine.geoIndex(GeoFiles.directory(app)))); }
                catch (Exception | LinkageError unreadable) { /* The rules can still be typed. */ }
            }
            Work.main.post(() -> done.accept(loaded));
        }, "geo-index").start();
    }

    static GeoIndex parse(String text) {
        if (text == null) return null;
        GeoIndex index = new GeoIndex();
        for (String line : text.split("\n")) {
            String[] part = line.split("\t");
            if (part.length < 3) continue;
            boolean ip = part[0].equals("ip");
            Category category = new Category(ip, part[1], Integer.parseInt(part[2]),
                    part.length > 3 ? Arrays.asList(part[3].split(",")) : Collections.emptyList());
            (ip ? index.countries : index.sites).add(category);
            index.all.put(category.rule(), category);
        }
        index.sites.sort(known(new ArrayList<>(SITES.keySet())));
        index.countries.sort(known(COUNTRIES));
        return index;
    }

    /** The known ones in their order, then the rest by name. */
    private static Comparator<Category> known(List<String> order) {
        Map<String,Integer> places = new HashMap<>();
        for (String code : order) places.put(code, places.size());
        return Comparator.<Category>comparingInt(c -> places.getOrDefault(c.code, order.size()))
                .thenComparing(c -> c.title.isEmpty() ? c.code : c.title);
    }

    Category find(boolean ip, String code) { return all.get((ip ? "geoip:" : "geosite:") + code); }

    /** Why the core would refuse the category of a rule, or null. */
    String problem(String rule) {
        boolean ip = rule.startsWith("geoip:");
        if (!ip && !rule.startsWith("geosite:")) return null;
        String[] part = rule.substring(rule.indexOf(':') + 1).split("@");
        String code = ip && part[0].startsWith("!") ? part[0].substring(1) : part[0];
        Category category = find(ip, code);
        if (category == null) return "В " + (ip ? "GeoIP нет страны" : "GeoSite нет списка") + " «" + code + "»";
        for (int i = 1; i < part.length; i++) if (!category.attributes.contains(part[i]))
            return "У списка «" + code + "» нет отметки @" + part[i];
        return null;
    }

    static String title(boolean ip, String code) {
        if (!ip) { String name = SITES.get(code); return name == null ? "" : name; }
        if (code.equals("private")) return "Локальная сеть";
        return code.matches("[a-z]{2}") ? Countries.name(code.toUpperCase(Locale.ROOT)) : code;
    }

    static String attribute(String key) {
        String text = ATTRIBUTES.get(key);
        return text == null ? "@" + key : text;
    }

    static String size(Category category) {
        return String.format(Countries.RU, "%,d ", category.count)
                + (category.ip ? plural(category.count, "сеть", "сети", "сетей") : plural(category.count, "запись", "записи", "записей"));
    }

    static String plural(int n, String one, String few, String many) {
        int tail = n % 100;
        if (tail > 10 && tail < 15) return many;
        tail %= 10;
        return tail == 1 ? one : tail > 1 && tail < 5 ? few : many;
    }
}
