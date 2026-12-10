package uy.chivito.orderapi;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
@AutoConfigureMockMvc
class OrderControllerTest {

    @Autowired
    MockMvc mvc;

    @Test
    void menuListsChivitos() throws Exception {
        mvc.perform(get("/menu"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.currency").value("UYU"))
                .andExpect(jsonPath("$.menu[0].id").value("chivito-al-plato"));
    }

    @Test
    void orderIsReceivedAndPriced() throws Exception {
        mvc.perform(post("/orders").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"item\":\"chivito-canadiense\",\"quantity\":2}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("RECEIVED"))
                .andExpect(jsonPath("$.total").value(1180));
    }

    @Test
    void savedOrderCanBeReadBack() throws Exception {
        var location = mvc.perform(post("/orders").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"item\":\"chivito-vegano\",\"quantity\":1}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getHeader("Location");
        mvc.perform(get(location))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.item").value("chivito-vegano"))
                .andExpect(jsonPath("$.status").value("RECEIVED"));
    }

    @Test
    void unknownItemIsRejected() throws Exception {
        mvc.perform(post("/orders").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"item\":\"hamburguesa\",\"quantity\":1}"))
                .andExpect(status().isBadRequest());
    }
}
