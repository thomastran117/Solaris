package backend.models.core;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.UUID;

/** Units of an order line drawn from one location, so a cancelled order puts them back there. */
@Entity
@Getter
@Setter
@NoArgsConstructor
@Table(name = "order_item_allocations", indexes = {
        @Index(name = "idx_order_item_allocation_item", columnList = "order_item_id")
})
public class OrderItemAllocation {

    @Id
    @org.hibernate.annotations.UuidGenerator(style = org.hibernate.annotations.UuidGenerator.Style.TIME)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "order_item_id", nullable = false)
    private OrderItem orderItem;

    /** Loose FK to {@code location_stocks.id}: the record must survive the location being removed. */
    @Column(name = "location_stock_id", nullable = false)
    private UUID locationStockId;

    @Column(nullable = false)
    private int quantity;
}
