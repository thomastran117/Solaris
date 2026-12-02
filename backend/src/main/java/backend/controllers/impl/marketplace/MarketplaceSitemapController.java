package backend.controllers.impl.marketplace;

import backend.dtos.responses.seo.CollectionSitemapEntry;
import backend.dtos.responses.seo.ProductSitemapEntry;
import backend.dtos.responses.seo.SitemapPageResponse;
import backend.exceptions.http.AppHttpException;
import backend.exceptions.http.InternalServerErrorException;
import backend.services.impl.seo.SitemapServiceImpl;
import backend.services.intf.seo.SitemapService;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Public, anonymous feeds the storefront turns into {@code /sitemap.xml}. They expose only ids,
 * slugs and modification times of URLs that are already publicly reachable.
 */
@Validated
@RestController
@RequestMapping("/marketplaces/{marketplaceId}/sitemap")
public class MarketplaceSitemapController {

    private final SitemapService sitemapService;

    public MarketplaceSitemapController(SitemapService sitemapService) {
        this.sitemapService = sitemapService;
    }

    @GetMapping("/products")
    public ResponseEntity<SitemapPageResponse<ProductSitemapEntry>> products(
            @PathVariable UUID marketplaceId,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "1000") @Min(1) @Max(SitemapServiceImpl.MAX_PAGE_SIZE) int size) {
        try {
            return ResponseEntity.ok(sitemapService.productEntries(marketplaceId, page, size));
        } catch (AppHttpException e) {
            throw e;
        } catch (Exception e) {
            throw new InternalServerErrorException();
        }
    }

    @GetMapping("/collections")
    public ResponseEntity<SitemapPageResponse<CollectionSitemapEntry>> collections(
            @PathVariable UUID marketplaceId,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "1000") @Min(1) @Max(SitemapServiceImpl.MAX_PAGE_SIZE) int size) {
        try {
            return ResponseEntity.ok(sitemapService.collectionEntries(marketplaceId, page, size));
        } catch (AppHttpException e) {
            throw e;
        } catch (Exception e) {
            throw new InternalServerErrorException();
        }
    }
}
