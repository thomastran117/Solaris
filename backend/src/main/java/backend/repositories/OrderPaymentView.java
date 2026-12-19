package backend.repositories;

import backend.models.enums.OrderStatus;

import java.util.UUID;

/** What settling an order's payment needs, read without loading the entity. */
public record OrderPaymentView(UUID id, OrderStatus status, String paymentIntentId) {}
