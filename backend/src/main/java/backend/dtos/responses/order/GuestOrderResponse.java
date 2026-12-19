package backend.dtos.responses.order;

/** @param accessToken send it as {@code X-Order-Token}; it is shown once and only stored as a hash */
public record GuestOrderResponse(OrderResponse order, String accessToken) {}
