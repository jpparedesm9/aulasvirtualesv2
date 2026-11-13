package cloud.aulasvirtuales.lms.support;

import com.jayway.jsonpath.JsonPath;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** Cliente mínimo de la API de un tenant para los tests de integración. */
public class TenantApi {
    private final MockMvcTester mvc;
    private final String host;

    public TenantApi(MockMvcTester mvc, String host) {
        this.mvc = mvc;
        this.host = host;
    }

    public String login(String login, String password) {
        return json(mvc.post().uri("/api/auth/login").header("Host", host).contentType(MediaType.APPLICATION_JSON)
                .content("{\"login\":\"%s\",\"password\":\"%s\"}".formatted(login, password)).exchange(), "$.accessToken");
    }

    public MvcTestResult get(String token, String uri) {
        return mvc.get().uri(uri).header("Host", host).header("Authorization", "Bearer " + token).exchange();
    }

    public MvcTestResult post(String token, String uri, String json) {
        return mvc.post().uri(uri).header("Host", host).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(json).exchange();
    }

    public MvcTestResult postCsv(String token, String uri, String csv) {
        return mvc.post().uri(uri).header("Host", host).header("Authorization", "Bearer " + token)
                .contentType("text/csv").content(csv).exchange();
    }

    public MvcTestResult patch(String token, String uri, String json) {
        return mvc.patch().uri(uri).header("Host", host).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(json).exchange();
    }

    public MvcTestResult put(String token, String uri, String json) {
        return mvc.put().uri(uri).header("Host", host).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(json).exchange();
    }

    public MvcTestResult delete(String token, String uri) {
        return mvc.delete().uri(uri).header("Host", host).header("Authorization", "Bearer " + token).exchange();
    }

    public MvcTestResult deleteJson(String token, String uri, String json) {
        return mvc.delete().uri(uri).header("Host", host).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(json).exchange();
    }

    public static <T> T json(MvcTestResult r, String path) {
        return JsonPath.read(body(r), path);
    }

    public static String body(MvcTestResult r) {
        try {
            return r.getResponse().getContentAsString();
        } catch (java.io.UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Crea un usuario con la clave {@code ClaveUser123} y devuelve su id. */
    public String createUser(String adminToken, String username) {
        MvcTestResult r = post(adminToken, "/api/tenant/users",
                "{\"username\":\"%s\",\"email\":\"%s@%s.test\",\"displayName\":\"%s\",\"password\":\"ClaveUser123\"}"
                        .formatted(username, username, host.split("\\.")[0], "Usuario " + username));
        if (r.getResponse().getStatus() != 201) throw new IllegalStateException("createUser " + username + ": " + r.getResponse().getStatus());
        return json(r, "$.user.id");
    }
}
