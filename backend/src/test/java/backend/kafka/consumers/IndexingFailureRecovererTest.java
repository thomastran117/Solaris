package backend.kafka.consumers;

import backend.models.core.IndexingFailure;
import backend.repositories.IndexingFailureRepository;
import backend.testutil.TestIds;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.kafka.listener.ConsumerRecordRecoverer;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class IndexingFailureRecovererTest {

    private static final UUID ID = TestIds.uuid(1);

    private IndexingFailureRepository repository;
    private ConsumerRecordRecoverer deadLetter;
    private IndexingFailureRecoverer recoverer;

    @BeforeEach
    void setUp() {
        repository = mock(IndexingFailureRepository.class);
        deadLetter = mock(ConsumerRecordRecoverer.class);
        recoverer = new IndexingFailureRecoverer(repository, "bundle-events", deadLetter);
    }

    @Test
    void productRecord_isRecordedForRetry() {
        recoverer.accept(new ConsumerRecord<>("product-events", 0, 1L, ID.toString(), null),
                new RuntimeException("ES down"));

        IndexingFailure f = saved();
        assertThat(f.getDocumentType()).isEqualTo("PRODUCT");
        assertThat(f.getDocumentId()).isEqualTo(ID);
        assertThat(f.getOperation()).isEqualTo("INDEX");
        assertThat(f.getErrorMessage()).isEqualTo("ES down");
        verifyNoInteractions(deadLetter);
    }

    @Test
    void bundleRecord_isRecordedAsBundle() {
        recoverer.accept(new ConsumerRecord<>("bundle-events", 0, 1L, ID.toString(), null), new RuntimeException("x"));

        assertThat(saved().getDocumentType()).isEqualTo("BUNDLE");
    }

    @Test
    void longErrorMessage_isTruncated() {
        recoverer.accept(new ConsumerRecord<>("product-events", 0, 1L, ID.toString(), null),
                new RuntimeException("e".repeat(900)));

        assertThat(saved().getErrorMessage()).hasSize(500);
    }

    @Test
    void unidentifiableRecord_goesToTheDeadLetterTopic() {
        ConsumerRecord<String, Object> record = new ConsumerRecord<>("product-events", 0, 1L, "garbage", null);
        RuntimeException error = new RuntimeException("bad");

        recoverer.accept(record, error);

        verify(deadLetter).accept(record, error);
        verify(repository, never()).save(any());
    }

    private IndexingFailure saved() {
        ArgumentCaptor<IndexingFailure> f = ArgumentCaptor.forClass(IndexingFailure.class);
        verify(repository).save(f.capture());
        return f.getValue();
    }
}
