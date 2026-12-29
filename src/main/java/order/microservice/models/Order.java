package order.microservice.models;

import lombok.*;

@Getter
@Setter
@Builder
@EqualsAndHashCode
@ToString
public class Order {
    private String id;
    private double amount;
    private String description;
}
