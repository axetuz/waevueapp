package app.waevue.demo.network;

import java.io.*;
import org.json.*;

/** Sends one request. The tests put their own answers here. */
public interface ApiTransport {
    JSONObject call(String path, String token, JSONObject body) throws Exception;
    default JSONObject mutate(String method, String path, String token, byte[] body, String type) throws Exception {
        return ApiRequest.exchange(method,path,token,body,type);
    }
}
