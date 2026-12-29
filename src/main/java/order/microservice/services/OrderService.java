package order.microservice.services;

import order.microservice.models.Order;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

@Service
public class OrderService {

    Map<Integer, String> ORDER_STATUS = Map.of(0,"Pending", 1, "Out for Delivery", 2, "Delivered");

    public List<Order> getOrders() {
        List<Order> orderList = new ArrayList<>();
        for(int i = 0; i < 50; i++){
            Order order = Order.builder()
                    .amount(Math.round(ThreadLocalRandom.current().nextDouble(200, 1000)*100)/100.0)
                    .id(UUID.randomUUID().toString())
                    .description("Your order status is : " + ORDER_STATUS.get(ThreadLocalRandom.current().nextInt(0,3)))
                    .build();
            orderList.add(order);
        }
        return orderList;
    }
}
