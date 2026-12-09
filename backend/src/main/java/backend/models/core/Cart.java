package backend.models.core;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.UUID;

/** One row per buyer with a cart. Every cart write updates it first, so writes run one at a time. */
@Entity
@Getter
@NoArgsConstructor
@Table(name = "carts")
public class Cart {

    @Id
    private UUID userId;

    @Column(nullable = false)
    private Instant updatedAt;
}
