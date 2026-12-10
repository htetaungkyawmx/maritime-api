package com.mdt.maritime.ai;

import com.mdt.maritime.config.MaritimeProperties;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.imageio.ImageIO;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Talks to the RemoteCLIP helper (ai-service/clip_server.py), which turns text and pictures into vectors of unit
 * length: the closer two vectors point, the more alike the text or pictures are.
 */
@Slf4j
@Component
public class ClipClient {

    /** Pictures per request; each tile is a small PNG, so a batch stays a few MB. */
    static final int BATCH = 128;
    private static final Duration RECHECK = Duration.ofSeconds(30);

    record Health(String model, String device, int dimensions) {
    }

    record Vectors(float[][] vectors) {
    }

    private final RestClient http;
    private final MaritimeProperties.Clip settings;
    private final JsonMapper mapper = JsonMapper.builder().build();
    private volatile Optional<Health> health = Optional.empty();
    private volatile Instant checked = Instant.EPOCH;

    @Autowired
    ClipClient(MaritimeProperties props) {
        this(RestClient.builder().requestFactory(withTimeouts()).baseUrl(props.clip().url()).build(), props.clip());
    }

    ClipClient(RestClient http, MaritimeProperties.Clip settings) {
        this.http = http;
        this.settings = settings;
    }

    private static JdkClientHttpRequestFactory withTimeouts() {
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build());
        factory.setReadTimeout(Duration.ofMinutes(2));
        return factory;
    }

    /** The model's name if the helper is switched on and answering; asked again at most every 30 seconds. */
    public Optional<String> model() {
        if (!settings.enabled()) {
            return Optional.empty();
        }
        if (Duration.between(checked, Instant.now()).compareTo(RECHECK) > 0) {
            try {
                health = Optional.ofNullable(http.get().uri("/health").retrieve().body(Health.class));
            } catch (RestClientException e) {
                log.debug("RemoteCLIP helper not answering: {}", e.getMessage());
                health = Optional.empty();
            }
            checked = Instant.now();
        }
        return health.map(Health::model);
    }

    public float[][] text(List<String> texts) {
        return post("/text", Map.of("texts", texts), texts.size());
    }

    public float[][] images(List<BufferedImage> pictures) {
        List<float[]> out = new ArrayList<>();
        for (int i = 0; i < pictures.size(); i += BATCH) {
            List<String> batch = pictures.subList(i, Math.min(pictures.size(), i + BATCH)).stream().map(ClipClient::png).toList();
            out.addAll(List.of(post("/images", Map.of("images", batch), batch.size())));
        }
        return out.toArray(float[][]::new);
    }

    private float[][] post(String path, Map<String, List<String>> body, int expected) {
        // sent as bytes so the request has a length; the helper does not read chunked bodies
        byte[] json = mapper.writeValueAsBytes(body);
        Vectors v = http.post().uri(path).contentType(MediaType.APPLICATION_JSON).body(json).retrieve().body(Vectors.class);
        if (v == null || v.vectors() == null || v.vectors().length != expected) {
            throw new IllegalStateException("The RemoteCLIP helper gave an unexpected answer");
        }
        return v.vectors();
    }

    private static String png(BufferedImage img) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(img, "png", out);
            return Base64.getEncoder().encodeToString(out.toByteArray());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static double dot(float[] a, float[] b) {
        double sum = 0;
        for (int i = 0; i < a.length; i++) {
            sum += a[i] * b[i];
        }
        return sum;
    }

    /** The average direction of several vectors, made unit length again. */
    static float[] mean(float[]... vectors) {
        float[] m = new float[vectors[0].length];
        for (float[] v : vectors) {
            for (int i = 0; i < m.length; i++) {
                m[i] += v[i];
            }
        }
        double norm = Math.sqrt(dot(m, m));
        for (int i = 0; i < m.length; i++) {
            m[i] /= (float) Math.max(norm, 1e-9);
        }
        return m;
    }
}
