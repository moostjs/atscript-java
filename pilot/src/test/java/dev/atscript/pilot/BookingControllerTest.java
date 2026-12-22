package dev.atscript.pilot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.atscript.AtSerializer;
import dev.atscript.SerializeOptions;
import dev.atscript.pilot.models.Booking;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

@SpringBootTest
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.BEFORE_EACH_TEST_METHOD)
class BookingControllerTest {
  private static final String BOOKING =
      """
      {"email":"ann@example.com","name":"Ann","seats":2,"room":"quiet","budget":"10.50",\
      "payment":{"kind":"card","last4":"1234"},"guests":[{"name":"Bo"}],"rules":true}""";

  @Autowired MockMvcTester mvc;

  private MvcTestResult post(String body) {
    return mvc.post()
        .uri("/api/bookings")
        .contentType(MediaType.APPLICATION_JSON)
        .content(body)
        .exchange();
  }

  @Test
  void servesTheType() {
    var result = mvc.get().uri("/api/bookings/form").exchange();
    assertThat(result)
        .hasStatusOk()
        .hasContentTypeCompatibleWith(MediaType.APPLICATION_JSON)
        .bodyText()
        .isEqualTo(
            AtSerializer.toJson(Booking.TYPE.node(), SerializeOptions.DEFAULT.refDepth(0.5)));
  }

  @Test
  void acceptsAndListsABooking() {
    assertThat(post(BOOKING))
        .hasStatus(201)
        .bodyText()
        .isEqualTo(BOOKING);
    assertThat(mvc.get().uri("/api/bookings").exchange())
        .hasStatusOk()
        .bodyText()
        .isEqualTo("[" + BOOKING + "]");
  }

  @Test
  void answersInvalidValuesAsMoostDoes() {
    var result = post(BOOKING.replace("\"seats\":2", "\"seats\":20").replace("1234", "12"));
    assertThat(result)
        .hasStatus(400)
        .bodyText()
        .isEqualTo(
            """
            {"message":"seats: We have twelve seats","statusCode":400,"errors":[\
            {"path":"seats","message":"We have twelve seats","code":"MAX",\
            "params":{"max":12,"actual":20},"custom":true},\
            {"path":"payment.last4","message":"Four digits","code":"PATTERN",\
            "params":{"pattern":"^[0-9]{4}$"},"custom":true}],"error":"Bad Request"}""");
  }

  @Test
  void answersTheAppsOwnChecksTheSameWay() {
    post(BOOKING);
    assertThat(post(BOOKING))
        .hasStatus(400)
        .bodyJson()
        .extractingPath("$.errors[0].path")
        .isEqualTo("email");
  }

  @Test
  void answersABrokenBody() {
    for (String body : new String[] {"{\"email\":", "", "null"}) {
      assertEquals(400, post(body).getResponse().getStatus(), body);
    }
  }
}
