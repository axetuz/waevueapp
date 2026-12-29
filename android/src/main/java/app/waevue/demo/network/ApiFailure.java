package app.waevue.demo.network;

import java.io.*;
import org.json.*;

/** The API refused: the HTTP status and its error code. */
public final class ApiFailure extends IOException {
    public final int status;
    public final String code;
    public ApiFailure(int status) { this(status,""); }
    public ApiFailure(int status, String code) { this.status = status; this.code = code; }
}
