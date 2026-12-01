package backend.services.impl.search;

import backend.dtos.responses.general.PagedResponse;
import backend.dtos.responses.search.IndexingFailureResponse;
import backend.dtos.responses.search.IndexingRetryResponse;
import backend.exceptions.http.ResourceNotFoundException;
import backend.models.core.IndexingFailure;
import backend.models.enums.IndexingFailureStatus;
import backend.repositories.IndexingFailureRepository;
import backend.services.impl.IndexingRetryScheduler;
import backend.services.intf.search.SearchIndexAdminService;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
public class SearchIndexAdminServiceImpl implements SearchIndexAdminService {

    private final IndexingFailureRepository failureRepository;
    private final IndexingRetryScheduler retryScheduler;

    public SearchIndexAdminServiceImpl(IndexingFailureRepository failureRepository,
                                       IndexingRetryScheduler retryScheduler) {
        this.failureRepository = failureRepository;
        this.retryScheduler = retryScheduler;
    }

    @Override
    public PagedResponse<IndexingFailureResponse> listFailures(IndexingFailureStatus status, int page, int size) {
        PageRequest pageable = PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "createdAt"));
        Page<IndexingFailure> rows = status == null
                ? failureRepository.findAll(pageable)
                : failureRepository.findAllByStatus(status, pageable);
        return new PagedResponse<>(rows.map(IndexingFailureResponse::from));
    }

    @Override
    public IndexingRetryResponse retryFailure(UUID failureId) {
        IndexingFailure failure = failureRepository.findById(failureId)
                .orElseThrow(() -> new ResourceNotFoundException("Indexing failure not found with id: " + failureId));
        return new IndexingRetryResponse(failureId, retryScheduler.redrive(failure));
    }
}
