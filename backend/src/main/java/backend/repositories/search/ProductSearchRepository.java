package backend.repositories.search;

import backend.documents.ProductDocument;
import org.springframework.data.elasticsearch.repository.ElasticsearchRepository;
import org.springframework.stereotype.Repository;

import java.util.UUID;
import java.util.stream.Stream;

@Repository
public interface ProductSearchRepository extends ElasticsearchRepository<ProductDocument, UUID> {

    /**
     * Every indexed document of one company (scrolled, not paged) — used by the company reindex to
     * find orphans: documents whose product row no longer exists. Close the stream after use.
     */
    Stream<ProductDocument> streamByCompanyId(UUID companyId);
}
