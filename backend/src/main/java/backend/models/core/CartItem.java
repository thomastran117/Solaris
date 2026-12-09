package backend.models.core;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.UuidGenerator;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * A product or a configured kit in a buyer's cart. Name, image and price are what the buyer was
 * shown; the quote and the order always price from the catalog.
 */
@Entity
@Getter
@Setter
@NoArgsConstructor
@Table(name = "cart_items", uniqueConstraints =
        @UniqueConstraint(name = "uk_cart_item_line", columnNames = {"user_id", "line_key"}))
public class CartItem {

    public record KitSelection(UUID slotId, UUID productId, UUID variantId, int quantity) {}

    @Id
    @UuidGenerator(style = UuidGenerator.Style.TIME)
    private UUID id;

    @Column(nullable = false, updatable = false)
    private UUID userId;

    /** Identifies what is being bought, so adding the same thing twice updates one line. */
    @Column(nullable = false, updatable = false, length = 64)
    private String lineKey;

    /** Set for product lines, null for kits. */
    @Column(updatable = false)
    private UUID productId;

    @Column(updatable = false)
    private UUID variantId;

    /** Set for kit lines, null for products. */
    @Column(updatable = false)
    private UUID kitId;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(updatable = false)
    private List<KitSelection> kitSelections;

    @Column(nullable = false)
    private int quantity;

    /** Price the buyer last accepted. Only used to tell them when it changed. */
    @Column(nullable = false, precision = 12, scale = 2)
    private BigDecimal unitPrice;

    @Column(nullable = false, length = 3)
    private String currency;

    @Column(nullable = false)
    private UUID companyId;

    @Column(nullable = false, length = 255)
    private String name;

    /** Variant title, or the chosen kit components. */
    @Column(length = 1000)
    private String detail;

    @Column(length = 500)
    private String thumbnailUrl;

    @Column(nullable = false, updatable = false)
    private Instant addedAt;
}
