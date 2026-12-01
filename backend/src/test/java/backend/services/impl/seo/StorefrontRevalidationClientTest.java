package backend.services.impl.seo;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class StorefrontRevalidationClientTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @SuppressWarnings("unchecked")
    private HttpClient httpClientAnswering(int status) throws Exception {
        HttpClient http = mock(HttpClient.class);
        HttpResponse<Void> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(status);
        when(http.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn((HttpResponse) response);
        return http;
    }

    @Test
    void disabledWithoutUrlOrSecret_sendsNothing() throws Exception {
        HttpClient http = httpClientAnswering(200);
        new StorefrontRevalidationClient("", "s3cret", objectMapper, http).revalidate(List.of("product:1"));
        new StorefrontRevalidationClient("http://frontend:3000/revalidate", " ", objectMapper, http)
                .revalidate(List.of("product:1"));

        verifyNoInteractions(http);
        assertThat(new StorefrontRevalidationClient(null, null, objectMapper, http).isEnabled()).isFalse();
    }

    @Test
    void postsSortedDistinctTags_withTheSecretHeader() throws Exception {
        HttpClient http = httpClientAnswering(200);
        StorefrontRevalidationClient client =
                new StorefrontRevalidationClient("http://frontend:3000/revalidate", "s3cret", objectMapper, http);

        client.revalidate(List.of("product:b", "product:a", "product:b"));

        ArgumentCaptor<HttpRequest> request = ArgumentCaptor.forClass(HttpRequest.class);
        verify(http).send(request.capture(), any());
        assertThat(request.getValue().uri().toString()).isEqualTo("http://frontend:3000/revalidate");
        assertThat(request.getValue().method()).isEqualTo("POST");
        assertThat(request.getValue().headers().firstValue(StorefrontRevalidationClient.SECRET_HEADER)).contains("s3cret");
    }

    @Test
    void nonSuccessStatus_throwsSoTheConsumerRetries() throws Exception {
        StorefrontRevalidationClient client = new StorefrontRevalidationClient(
                "http://frontend:3000/revalidate", "s3cret", objectMapper, httpClientAnswering(401));

        assertThatThrownBy(() -> client.revalidate(List.of("product:1")))
                .hasMessageContaining("HTTP 401")
                .hasMessageNotContaining("s3cret");
    }

    @Test
    void quietVariant_neverThrows() throws Exception {
        StorefrontRevalidationClient client = new StorefrontRevalidationClient(
                "http://frontend:3000/revalidate", "s3cret", objectMapper, httpClientAnswering(503));

        client.revalidateQuietly(List.of("collection:summer"));
    }

    @Test
    void largeTagSets_areSplitIntoBoundedRequests() throws Exception {
        HttpClient http = httpClientAnswering(200);
        StorefrontRevalidationClient client =
                new StorefrontRevalidationClient("http://frontend:3000/revalidate", "s3cret", objectMapper, http);

        client.revalidate(IntStream.range(0, StorefrontRevalidationClient.MAX_TAGS_PER_REQUEST + 1)
                .mapToObj(i -> "product:" + i).toList());

        verify(http, times(2)).send(any(HttpRequest.class), any());
    }
}
