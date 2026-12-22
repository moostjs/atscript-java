package dev.atscript.pilot;

import dev.atscript.AtNode;
import dev.atscript.ValidationError;
import dev.atscript.ValidationException;
import dev.atscript.pilot.models.Booking;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/bookings")
class BookingController {
  private final List<Booking> bookings = new CopyOnWriteArrayList<>();

  /** The type the browser builds the form from. */
  @GetMapping("/form")
  AtNode form() {
    return Booking.TYPE.node();
  }

  @GetMapping
  List<Booking> list() {
    return bookings;
  }

  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  Booking create(@RequestBody Booking booking) {
    if (bookings.stream().anyMatch(other -> other.email().equals(booking.email()))) {
      throw new ValidationException(
          List.of(ValidationError.of("email", "There is a booking for this address already")));
    }
    bookings.add(booking);
    return booking;
  }
}
