package backend.controllers.impl.company;

import java.util.UUID;
import backend.dtos.responses.product.CatalogSearchResponse;
import backend.exceptions.http.AppHttpException;
import backend.exceptions.http.InternalServerErrorException;
import backend.services.intf.products.ProductService;

import backend.services.impl.products.CatalogSort;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;

/**
 * Public, anonymous-safe storefront search for a single company at
 * {@code /c/{id}}. Mirrors {@code MarketplaceCatalogController} but scopes
 * the ES query to {@code companyId} only.
 */
@Validated
@RestController
@RequestMapping("/companies/{companyId}/catalog")
public class CompanyCatalogController {

    private final ProductService productService;

    public CompanyCatalogController(ProductService productService) {
        this.productService = productService;
    }

    @GetMapping("/search")
    public ResponseEntity<CatalogSearchResponse> searchCatalog(
            @PathVariable UUID companyId,
            @RequestParam(required = false) @Size(max = 200) String q,
            @RequestParam(required = false) @Size(max = 100) String category,
            @RequestParam(required = false) @Size(max = 100) String brand,
            @RequestParam(required = false) @DecimalMin(value = "0", message = "minPrice must not be negative") BigDecimal minPrice,
            @RequestParam(required = false) @DecimalMin(value = "0", message = "maxPrice must not be negative") BigDecimal maxPrice,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(50) int size,
            @RequestParam(defaultValue = "relevance") @Pattern(regexp = CatalogSort.ALLOWED_PATTERN, message = CatalogSort.ALLOWED_MESSAGE) String sort,
            @RequestParam(defaultValue = "desc") @Pattern(regexp = "^(?i)(asc|desc)$", message = "Direction must be asc or desc") String direction,
            @RequestParam(required = false) Boolean inStock) {
        try {
            return ResponseEntity.ok(productService.searchCompanyCatalog(
                    companyId, q, category, brand, minPrice, maxPrice,
                    page, size, sort, direction, inStock));
        } catch (AppHttpException e) {
            throw e;
        } catch (Exception e) {
            throw new InternalServerErrorException();
        }
    }
}
