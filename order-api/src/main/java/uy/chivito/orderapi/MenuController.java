package uy.chivito.orderapi;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class MenuController {

    private final TruckProperties truck;

    public MenuController(TruckProperties truck) {
        this.truck = truck;
    }

    @GetMapping("/menu")
    public TruckProperties menu() {
        return truck;
    }
}
