package app.waevue.demo.network;

import app.waevue.demo.BuildConfig;
import app.waevue.demo.account.Avatar;
import app.waevue.demo.dev.HttpLog;
import java.io.*;
import java.util.Arrays;
import javax.net.ssl.HttpsURLConnection;
import org.json.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** One request to the API over HTTPS. */
public final class ApiRequest {
    private ApiRequest() {}

    static JSONObject request(String path, String token, JSONObject body) throws Exception {
        return exchange(body==null ? "GET" : "POST",path,token,
                body==null ? null : body.toString().getBytes(UTF_8),"application/json");
    }

    static JSONObject exchange(String method, String path, String token, byte[] bytes, String type) throws Exception {
        HttpsURLConnection conn = Http.request(WaevueApi.BASE + path);
        long started=BuildConfig.DEBUG ? android.os.SystemClock.elapsedRealtimeNanos() : 0;
        int status=0;
        JSONObject response=null;
        String raw=null;
        Exception failure=null;
        try {
            if (token != null) conn.setRequestProperty("Authorization", "Bearer " + token);
            conn.setRequestMethod(method);
            if (bytes != null) {
                conn.setRequestProperty("Content-Type",type);
                conn.setDoOutput(true);
                conn.setFixedLengthStreamingMode(bytes.length);
                try (OutputStream out = conn.getOutputStream()) { out.write(bytes); }
                finally { Arrays.fill(bytes, (byte)0); }
            }
            status = conn.getResponseCode();
            if (status < 200 || status >= 300) {
                String code = "";
                try (InputStream input = conn.getErrorStream()) {
                    if (input!=null) {
                        if (BuildConfig.DEBUG && HttpLog.capturing(started)) {
                            raw=new String(Avatar.read(input,512*1024),UTF_8);
                            response=new JSONObject(raw);
                            code=response.optString("code");
                        } else {
                            byte[] buffer = new byte[4096];
                            int size = 0, n;
                            while (size<buffer.length && (n=input.read(buffer,size,buffer.length-size))>0) size+=n;
                            if (size>0) {
                                response=new JSONObject(new String(buffer,0,size,UTF_8));
                                code=response.optString("code");
                            }
                        }
                    }
                } catch (IOException | JSONException ignored) {}
                throw new ApiFailure(status,code);
            }
            if (status==204 || path.equals("/auth/app/sign-out")) return new JSONObject().put("success",true);
            raw=Http.readBody(conn,512*1024);
            response=raw.isEmpty()?new JSONObject().put("success",true):new JSONObject(raw);
            return response;
        } catch (Exception problem) {
            failure=problem;
            throw problem;
        } finally {
            if (BuildConfig.DEBUG) HttpLog.record(started,method,path,conn,status,response,failure,raw);
            conn.disconnect();
        }
    }
}
