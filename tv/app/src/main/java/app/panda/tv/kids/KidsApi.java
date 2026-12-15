package app.panda.tv.kids;

import org.json.JSONObject;
import java.io.IOException;
import java.util.concurrent.TimeUnit;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.MultipartBody;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/** 独立使用系统 TLS 校验，避免播放源客户端的宽松证书策略污染设备凭证。 */
public final class KidsApi {
    private static final long MAX_JSON = 1_048_576;
    private static final long MAX_IMAGE = 8_388_608;
    private static final OkHttpClient CLIENT = new OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS).followRedirects(false).followSslRedirects(false).build();
    private final HttpUrl base;
    private final String token;

    public KidsApi(String baseUrl, String token) {
        validateBaseUrl(baseUrl);
        String clean = baseUrl.replaceAll("/+$", "");
        base = HttpUrl.get(clean.endsWith("/api") ? clean + "/" : clean + "/api/");
        this.token = token == null ? "" : token;
    }

    public static void validateBaseUrl(String url) {
        HttpUrl parsed = HttpUrl.parse(url);
        if (parsed == null || (!parsed.scheme().equals("https") && !parsed.scheme().equals("http"))
                || !parsed.username().isEmpty() || !parsed.password().isEmpty()
                || parsed.query() != null || parsed.fragment() != null)
            throw new IllegalArgumentException("题库地址须为不含账号、查询参数的 HTTP 或 HTTPS 地址");
    }

    private HttpUrl resolve(String path) {
        HttpUrl resolved;
        if (path.startsWith("/api/")) resolved = base.resolve(path);
        else resolved = base.resolve(path.startsWith("/") ? path.substring(1) : path);
        if (resolved == null || !base.scheme().equals(resolved.scheme()) || !base.host().equals(resolved.host())
                || base.port() != resolved.port() || !resolved.encodedPath().startsWith("/api/"))
            throw new IllegalArgumentException("题库资源地址不属于当前服务");
        return resolved;
    }

    private Request.Builder requestBuilder(String path) {
        Request.Builder request = new Request.Builder().url(resolve(path));
        if (!token.isEmpty()) request.header("Authorization", "Bearer " + token);
        return request;
    }

    /** 同步接口，调用方必须在工作线程执行；204 返回空对象。 */
    public JSONObject request(String method, String path, JSONObject body) throws IOException {
        RequestBody payload = body == null ? null : RequestBody.create(body.toString(), MediaType.get("application/json; charset=utf-8"));
        if ((method.equals("POST") || method.equals("PUT") || method.equals("PATCH")) && payload == null)
            payload = RequestBody.create("{}", MediaType.get("application/json"));
        try (Response response = CLIENT.newCall(requestBuilder(path).method(method, payload).build()).execute()) {
            String value = response.peekBody(MAX_JSON + 1).string();
            if (value.length() > MAX_JSON) throw new ServiceError("题库响应过大", null);
            if (!response.isSuccessful()) throw error(response.code(), value);
            if (response.code() == 204) return new JSONObject();
            try { return new JSONObject(value); }
            catch (org.json.JSONException e) { throw new ServiceError("题库返回了无效数据", e); }
        }
    }

    private HttpUrl speechUrl(String task) {
        return base.newBuilder().addPathSegments("device/tasks").addPathSegment(task)
                .addPathSegment("speech").build();
    }

    JSONObject claimSpeech(String task, JSONObject body) throws IOException {
        return request("POST", speechUrl(task) + "/claim", body);
    }

    void failSpeech(String task, JSONObject body) throws IOException {
        request("POST", speechUrl(task) + "/fail", body);
    }

    okhttp3.Call speech(String task, String issue, String key) {
        HttpUrl.Builder url = speechUrl(task).newBuilder().addQueryParameter("issue_id", issue);
        if (key != null) url.addQueryParameter("key", key);
        return CLIENT.newCall(requestBuilder(url.build().toString()).get().build());
    }

    void uploadSpeech(String task, String issue, String lease, byte[] audio) throws IOException {
        MultipartBody payload = new MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("issue_id", issue)
                .addFormDataPart("lease", lease)
                .addFormDataPart("file", "speech.mp3", RequestBody.create(audio, MediaType.get("audio/mpeg")))
                .build();
        Request request = requestBuilder(speechUrl(task).toString()).post(payload).build();
        try (Response result = CLIENT.newCall(request).execute()) {
            if (!result.isSuccessful()) throw new IOException("朗读素材上传失败（" + result.code() + "）");
        }
    }

    public byte[] image(String path) throws IOException {
        try (Response response = CLIENT.newCall(requestBuilder(path).get().build()).execute()) {
            if (!response.isSuccessful()) throw new IOException("图片加载失败（" + response.code() + "）");
            String contentType = response.header("Content-Type", "");
            if (!(contentType.startsWith("image/png") || contentType.startsWith("image/jpeg") || contentType.startsWith("image/webp")))
                throw new IOException("图片格式不受支持");
            byte[] value = response.peekBody(MAX_IMAGE + 1).bytes();
            if (value.length > MAX_IMAGE) throw new IOException("题库图片过大");
            return value;
        }
    }

    private static final class ServiceError extends IOException {
        ServiceError(String message, Throwable cause) { super(message, cause); }
    }

    static String userMessage(IOException error) {
        if (error instanceof ServiceError) return error.getMessage();
        if (error instanceof java.io.InterruptedIOException) return "连接题库超时，请稍后重试。";
        if (error instanceof javax.net.ssl.SSLException) return "无法建立安全连接，请检查题库证书和电视时间。";
        return "无法连接题库，请检查网络和服务地址后重试。";
    }

    private IOException error(int status, String value) {
        String detail = "题库请求失败（" + status + "）";
        try {
            Object message = new JSONObject(value).opt("detail");
            if (message instanceof String && ((String) message).length() <= 300) detail = (String) message;
        } catch (org.json.JSONException ignored) {
            // HTTP 状态保留错误上下文，HTML 错误页不展示给用户。
        }
        return new ServiceError(detail, null);
    }
}
