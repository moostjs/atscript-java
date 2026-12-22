package dev.atscript.benchmarks;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import dev.atscript.AtJson;
import dev.atscript.AtSerializer;
import dev.atscript.SerializeOptions;
import dev.atscript.ValidationError;
import dev.atscript.Validator;
import dev.atscript.pilot.models.Booking;
import dev.atscript.spring.AtscriptJacksonModule;
import java.math.BigDecimal;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.profile.GCProfiler;
import org.openjdk.jmh.runner.Runner;
import org.openjdk.jmh.runner.options.CommandLineOptions;
import org.openjdk.jmh.runner.options.OptionsBuilder;
import tools.jackson.databind.json.JsonMapper;

/** What a request with an Atscript model costs, next to the same record read by plain Jackson. */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 3, time = 1)
@Fork(1)
public class ModelBenchmark {
  static final String VALID =
      """
      {"email":"ann@example.com","name":"Ann","seats":2,"room":"quiet","budget":"10.50",\
      "payment":{"kind":"invoice","company":"Shop"},"guests":[{"name":"Bo"},{"name":"Cy"}],\
      "rules":true}""";

  /** The same shape without Atscript: no validation. */
  record PlainBooking(
      String email,
      String name,
      long seats,
      String room,
      BigDecimal budget,
      Payment payment,
      List<Guest> guests,
      boolean rules) {
    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "kind")
    @JsonSubTypes({
      @JsonSubTypes.Type(value = Card.class, name = "card"),
      @JsonSubTypes.Type(value = Invoice.class, name = "invoice")
    })
    sealed interface Payment permits Card, Invoice {}

    record Card(String last4) implements Payment {}

    record Invoice(String company) implements Payment {}

    record Guest(String name) {}
  }

  final JsonMapper plain = JsonMapper.builder().build();
  final JsonMapper atscript = JsonMapper.builder().addModule(new AtscriptJacksonModule()).build();
  final Validator validator = Booking.TYPE.validator();
  final Object valid = AtJson.parse(VALID);
  final Object invalid =
      AtJson.parse(VALID.replace("\"seats\":2", "\"seats\":20").replace("ann@", "ann"));
  final Booking booking = Booking.TYPE.parse(valid);
  final PlainBooking plainBooking = plain.readValue(VALID, PlainBooking.class);

  @Benchmark
  public List<ValidationError> validateValid() {
    return validator.validate(valid);
  }

  @Benchmark
  public List<ValidationError> validateInvalid() {
    return validator.validate(invalid);
  }

  @Benchmark
  public Booking bind() {
    return Booking.TYPE.bind(valid);
  }

  @Benchmark
  public Booking readAtscript() {
    return atscript.readValue(VALID, Booking.class);
  }

  @Benchmark
  public PlainBooking readPlainJackson() {
    return plain.readValue(VALID, PlainBooking.class);
  }

  @Benchmark
  public String writeAtscript() {
    return atscript.writeValueAsString(booking);
  }

  @Benchmark
  public String writePlainJackson() {
    return plain.writeValueAsString(plainBooking);
  }

  @Benchmark
  public String serializeType() {
    return AtSerializer.toJson(Booking.TYPE.node(), SerializeOptions.DEFAULT.refDepth(0.5));
  }

  @Benchmark
  public String serveType() {
    return atscript.writeValueAsString(Booking.TYPE.node());
  }

  public static void main(String[] args) throws Exception {
    new Runner(
            new OptionsBuilder()
                .parent(new CommandLineOptions(args))
                .addProfiler(GCProfiler.class)
                .build())
        .run();
  }
}
