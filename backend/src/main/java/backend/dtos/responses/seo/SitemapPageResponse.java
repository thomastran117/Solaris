package backend.dtos.responses.seo;

import org.springframework.data.domain.Page;

import java.util.List;

/**
 * A page of sitemap entries. Deliberately not a {@code PagedResponse}: ApiResponseAdvice would
 * move the page counts into {@code meta}, and the storefront's sitemap generator needs
 * {@code totalPages} next to the entries to split the sitemap.
 */
public record SitemapPageResponse<T>(List<T> entries, int page, int size, int totalPages, long totalElements) {

    public static <T> SitemapPageResponse<T> of(Page<T> page) {
        return new SitemapPageResponse<>(page.getContent(), page.getNumber(), page.getSize(),
                page.getTotalPages(), page.getTotalElements());
    }
}
