package app.waevue.demo.routing;

import app.waevue.demo.Engine;
import android.content.SharedPreferences;
import org.json.JSONObject;
import java.util.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Rules and hints against the real core and the real geo files. */
public final class RoutingCheck {
    private RoutingCheck() {}

    private static void check(boolean ok,String what) { if (!ok) throw new AssertionError(what); }

    /** Returns the time to read the index and the longest search, in ms. */
    public static String run(String geo,byte[] profile,SharedPreferences prefs) throws Exception {
        long start=System.nanoTime();
        GeoIndex index=GeoIndex.parse(Engine.text(Engine.geoIndex(geo)));
        long read=(System.nanoTime()-start)/1000000;
        check(index!=null && index.sites.size()>1000 && index.countries.size()>200,"Index");
        for (String[] pair:new String[][]{{"","geosite:"},{"geos","geosite:"},{"geosite:","geosite:category-ads-all"},{"geosite:goo","geosite:google"},
                {"GEOSITE:YouTube","geosite:youtube"},{"geosite:google@","geosite:google@!cn"},{"geosite:google@a","geosite:google@ads"},{"geoip:","geoip:private"},
                {"geoip:!r","geoip:!ru"},{"россия","geoip:ru"},{"geoip:герм","geoip:de"},{"телег","geosite:telegram"},{"www.youtube.com","geosite:youtube"},{"ru","geoip:ru"}}) {
            Completion found=Completion.of(pair[0],index,8);
            boolean first=!found.hints.isEmpty() && found.hints.get(0).text.equals(pair[1]);
            boolean listed=false;
            for (Completion.Hint hint:found.hints) listed|=hint.text.equals(pair[1]);
            check(first || listed && pair[0].equals("россия"),"Hint «"+pair[0]+"»: "+(found.hints.isEmpty()?"none":found.hints.get(0).text));
            check(found.hints.size()<=8,"Too many hints");
        }
        for (String quiet:new String[]{"192.168.1.0/24","2001:db8::1","https://example.org","domain:example.org","geosite:nosuchlist"})
            check(Completion.of(quiet,index,8).hints.isEmpty(),"Hints for "+quiet);
        long worst=0;
        for (String text:new String[]{"","g","go","ca","a","geosite:","geosite:a","geoip:"}) {
            start=System.nanoTime();
            Completion.of(text,index,8);
            worst=Math.max(worst,(System.nanoTime()-start)/1000);
        }
        check(index.problem("geosite:google@ads")==null && index.problem("geoip:!ru")==null && index.problem("example.org")==null,"Known categories");
        check(index.problem("geosite:nosuch")!=null && index.problem("geosite:google@nosuch")!=null && index.problem("geoip:qq")!=null,"Unknown categories");

        prefs.edit().clear().commit();
        Engine.logLevel(2,false);
        RuleStore store=new RuleStore(prefs);
        String[] all={"example.org","пример.рф","domain:Example.net","full:a.example.org","keyword:ads","regexp:^ads{1,3}\\.example\\.org$",
                "geosite:google@ads","geosite:category-ru","192.0.2.0/24","2001:db8::1","geoip:ru","geoip:!private"};
        List<String> rules=new ArrayList<>();
        for (String rule:all) {
            rules.add(Rules.clean(rule));
            check(!Rules.explain(rules.get(rules.size()-1),index).isEmpty(),"No words for "+rule);
        }
        store.save(rules,2,null,2);
        check(store.entries(2).equals(rules),"Stored rules: "+store.entries(2));
        JSONObject parsed=Rules.parse(String.join("\n",rules));
        check(parsed.getJSONArray("domains").length()==8 && parsed.getJSONArray("ips").length()==4,"Kinds");
        check(Engine.launch(-1,geo,profile,1400,true,Routes.encode(prefs)),"Rules refused by the core");
        // An edited rule keeps its place, a repeated one moves to the new group.
        store.save(Collections.singletonList("full:b.example.org"),2,"full:a.example.org",2);
        check(store.entries(2).indexOf("full:b.example.org")==3,"Order");
        store.save(Collections.singletonList("geoip:ru"),0,null,0);
        check(store.entries(0).equals(Collections.singletonList("geoip:ru")) && !store.entries(2).contains("geoip:ru"),"Moved rule");
        for (String bad:new String[]{"regexp:(?=a)","regexp:(","geosite:","geoip:ru us","ext:geoip.dat:ru","localhost","1.2.3"})
            try { Rules.parse(bad); check(false,"Accepted "+bad); } catch (IllegalArgumentException expected) {}
        for (String missing:new String[]{"geosite:nosuch","geoip:qq"}) {
            byte[] routes=new JSONObject().put("preset",0).put("direct",Rules.parse(missing)).toString().getBytes(UTF_8);
            check(!Engine.launch(-1,geo,profile,1400,false,routes),"Core accepted "+missing);
            check(Engine.text(Engine.logs(0)).contains("в геобазах нет категории из правила "+missing),"Log of "+missing);
        }
        return "index "+read+" ms, hints "+worst/1000f+" ms";
    }
}
