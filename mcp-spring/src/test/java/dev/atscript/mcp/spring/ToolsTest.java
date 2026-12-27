package dev.atscript.mcp.spring;

import static org.assertj.core.api.Assertions.assertThat;

import dev.atscript.AtJson;
import dev.atscript.arbac.Arbac;
import dev.atscript.arbac.Grant;
import dev.atscript.arbac.Role;
import dev.atscript.arbac.spring.ArbacAction;
import dev.atscript.arbac.spring.ArbacResource;
import dev.atscript.db.RequestException;
import dev.atscript.fixtures.FindAnimals;
import dev.atscript.fixtures.FoundAnimal;
import dev.atscript.fixtures.FoundAnimals;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.server.ResponseStatusException;

/** Tools as an assistant uses them, over HTTP, in every form of the protocol the server can speak. */
abstract class ToolsTest {
  @SpringBootConfiguration
  @EnableAutoConfiguration
  @EnableMethodSecurity
  static class App {
    @Bean
    AnimalTools animals() {
      return new AnimalTools();
    }

    @Bean
    OwnerTools owners() {
      return new OwnerTools();
    }

    @Bean
    Arbac<Authentication> roles() {
      return Arbac.of(Role.<Authentication>named("VET").allow("owners", "delete"), Role.named("GUEST"));
    }

    @Bean
    InMemoryUserDetailsManager users() {
      return new InMemoryUserDetailsManager(
          User.withUsername("vet").password("{noop}v").roles("VET").build(),
          User.withUsername("guest").password("{noop}g").roles("GUEST").build());
    }

    @Bean
    SecurityFilterChain security(HttpSecurity http) throws Exception {
      return http.csrf(csrf -> csrf.disable())
          .httpBasic(Customizer.withDefaults())
          .authorizeHttpRequests(all -> all.anyRequest().authenticated())
          .build();
    }
  }

  static class AnimalTools {
    @AtTool(value = "find_animals", readOnly = true)
    FoundAnimals find(FindAnimals input) {
      if (input.name().equals("nothing")) {
        return null;
      }
      if (input.name().equals("wrong")) {
        return new FoundAnimals(
            List.of(new FoundAnimal(1, null, FoundAnimal.Kind.DOG, null, null)), 1);
      }
      return new FoundAnimals(
          List.of(
              new FoundAnimal(
                  9007199254740993L, input.name(), FoundAnimal.Kind.CAT, null, new BigDecimal("4.20"))),
          1);
    }

    @AtTool(description = "Who asks", readOnly = true)
    public Map<String, Object> whoami() {
      return Map.of("user", SecurityContextHolder.getContext().getAuthentication().getName());
    }

    @AtTool(value = "say", description = "Fails as it is told")
    String say(FindAnimals input) {
      switch (input.name()) {
        case "tool" -> throw new ToolException("DAY_FULL", "The day is full", Map.of("next", "2027-01-04"));
        case "request" -> throw RequestException.notFound();
        case "status" -> throw new ResponseStatusException(HttpStatus.CONFLICT, "Somebody was faster");
        case "server" -> throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "secret host");
        case "nothing" -> {
          return null;
        }
        case "bug" -> throw new IllegalStateException("secret");
        default -> {
          return "Hello " + input.name();
        }
      }
    }

    @AtTool(value = "for_vets", description = "By Spring Security")
    @PreAuthorize("hasRole('VET')")
    public String forVets() {
      return "ok";
    }
  }

  @ArbacResource("owners")
  static class OwnerTools {
    @AtTool(value = "delete_owner", description = "By the roles")
    @ArbacAction("delete")
    String delete(Grant grant) {
      return grant == null ? "no grant" : "deleted";
    }
  }

  // ── A client ──────────────────────────────────────────────────────────────

  private static final Pattern WRONG_FIELD = Pattern.compile("^(\\w+): (?:Expected|Unexpected)");

  @LocalServerPort private int port;
  private final HttpClient http = HttpClient.newHttpClient();

  /** Sends one message as a client of the protocol does, and gives the answer to it. */
  abstract Map<String, Object> send(String user, String method, Map<String, Object> params)
      throws Exception;

  HttpResponse<String> post(String user, Map<String, Object> message, Map<String, String> headers)
      throws Exception {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/mcp"))
            .header("Content-Type", "application/json")
            .header("Accept", "application/json, text/event-stream")
            .POST(BodyPublishers.ofString(AtJson.write(message)));
    headers.forEach(request::header);
    if (user != null) {
      String pair = user + ":" + user.charAt(0);
      request.header(
          "Authorization", "Basic " + Base64.getEncoder().encodeToString(pair.getBytes()));
    }
    return http.send(request.build(), BodyHandlers.ofString());
  }

  /** The result in an answer that is JSON, or a stream of one event. */
  static Map<String, Object> result(HttpResponse<String> answer) {
    assertThat(answer.statusCode()).as(answer.body()).isEqualTo(200);
    String text = answer.body();
    if (!text.startsWith("{")) {
      text = text.lines().filter(line -> line.startsWith("data:")).findFirst().orElseThrow().substring(5);
    }
    Map<String, Object> body = object(AtJson.parse(text));
    assertThat(body).as(text).doesNotContainKey("error");
    return object(body.get("result"));
  }

  static Map<String, Object> message(String method, Map<String, Object> params) {
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("jsonrpc", "2.0");
    out.put("id", 1);
    out.put("method", method);
    out.put("params", params);
    return out;
  }

  @SuppressWarnings("unchecked")
  static Map<String, Object> object(Object raw) {
    return (Map<String, Object>) raw;
  }

  private Map<String, Object> call(String user, String tool, Map<String, Object> input)
      throws Exception {
    return send(user, "tools/call", Map.of("name", tool, "arguments", input));
  }

  /** The texts of an answer. */
  private static List<Object> texts(Map<String, Object> answer) {
    return ((List<?>) answer.get("content")).stream().map(part -> object(part).get("text")).toList();
  }

  private void fails(String user, String tool, Map<String, Object> input, String... texts)
      throws Exception {
    Map<String, Object> answer = call(user, tool, input);
    assertThat(answer).containsEntry("isError", true).doesNotContainKey("structuredContent");
    assertThat(texts(answer)).containsExactly((Object[]) texts);
  }

  // ── What an assistant learns ──────────────────────────────────────────────

  @Test
  void theModelDescribesTheTool() throws Exception {
    Map<String, Map<String, Object>> tools = new LinkedHashMap<>();
    for (Object tool : (List<?>) send("guest", "tools/list", Map.of()).get("tools")) {
      tools.put((String) object(tool).get("name"), object(tool));
    }
    assertThat(tools).containsOnlyKeys("delete_owner", "find_animals", "for_vets", "say", "whoami");
    Map<String, Object> find = tools.get("find_animals");
    assertThat(find)
        .containsEntry("title", "Find animals")
        .containsEntry("description", "Finds the animals of the practice by name.");
    assertThat(object(find.get("annotations"))).containsEntry("readOnlyHint", true);
    Map<String, Object> name =
        object(object(object(find.get("inputSchema")).get("properties")).get("name"));
    assertThat(name)
        .containsEntry("description", "A part of the name is enough")
        .containsEntry("minLength", 2L);
    assertThat(tools.get("whoami"))
        .containsEntry("description", "Who asks")
        .doesNotContainKeys("title", "outputSchema");
  }

  /** (what {@code conformance/tools.ts} recorded) */
  @Test
  void asTheTypeScriptServer() throws Exception {
    Map<String, Object> golden =
        object(AtJson.parse(Files.readString(Path.of("../conformance/golden/tools.json"))));
    Map<Object, Map<String, Object>> tools = new LinkedHashMap<>();
    for (Object tool : (List<?>) send("vet", "tools/list", Map.of()).get("tools")) {
      tools.put(object(tool).get("name"), object(tool));
    }
    for (Object raw : (List<?>) golden.get("tools")) {
      Map<String, Object> expected = object(raw);
      Map<String, Object> hints = object(expected.get("annotations"));
      // (Java says of each hint what the protocol has for one that is left out)
      Map.of("readOnlyHint", false, "destructiveHint", true, "idempotentHint", false, "openWorldHint", true)
          .forEach(hints::putIfAbsent);
      if (expected.get("outputSchema") instanceof Map<?, ?> output) {
        // (a record has no null where a field is left out, so it is not promised either)
        expected.put("outputSchema", AtJson.parse(AtJson.write(output).replaceAll("\\[(\"\\w+\"),\"null\"]", "$1")));
      }
      assertThat(tools.get(expected.get("name"))).isEqualTo(expected);
    }
    for (Object raw : (List<?>) golden.get("calls")) {
      Map<String, Object> call = object(raw);
      Map<String, Object> expected = object(call.get("answer"));
      Map<String, Object> answer = call("vet", (String) call.get("name"), object(call.get("input")));
      assertThat(answer.getOrDefault("isError", false)).isEqualTo(expected.getOrDefault("isError", false));
      assertThat(answer.get("structuredContent")).isEqualTo(expected.get("structuredContent"));
      for (int i = 0; i < texts(expected).size(); i++) {
        Matcher field = WRONG_FIELD.matcher((String) texts(expected).get(i));
        if (field.find()) {
          // (the library of the protocol checks the input first, and says it in its words)
          assertThat((String) texts(answer).get(i)).contains(field.group(1));
        } else {
          assertThat(texts(answer).get(i)).isEqualTo(texts(expected).get(i));
        }
      }
    }
  }

  // ── Calls ─────────────────────────────────────────────────────────────────

  @Test
  void answersWithTheRecord() throws Exception {
    Map<String, Object> animal =
        Map.of("id", "9007199254740993", "name", "Rex", "kind", "cat", "weight", "4.20");
    Map<String, Object> answer = call("vet", "find_animals", Map.of("name", "Rex", "limit", 3));
    assertThat(answer.get("isError")).isNotEqualTo(true);
    assertThat(answer.get("structuredContent")).isEqualTo(Map.of("rows", List.of(animal), "total", 1L));
    assertThat(AtJson.parse((String) texts(answer).get(0))).isEqualTo(answer.get("structuredContent"));
    assertThat(texts(call("vet", "say", Map.of("name", "Ann")))).containsExactly("Hello Ann");
    Map<String, Object> nothing = call("vet", "say", Map.of("name", "nothing"));
    assertThat(nothing.get("isError")).isNotEqualTo(true);
    assertThat(texts(nothing)).containsExactly("");
  }

  @Test
  void runsAsTheUserOfTheRequest() throws Exception {
    assertThat(call("vet", "whoami", Map.of()).get("structuredContent")).isEqualTo(Map.of("user", "vet"));
    assertThat(call("guest", "whoami", Map.of()).get("structuredContent"))
        .isEqualTo(Map.of("user", "guest"));
    assertThat(post(null, message("tools/list", Map.of()), Map.of()).statusCode()).isEqualTo(401);
  }

  @Test
  void refusesWrongInput() throws Exception {
    Map<String, Object> answer = call("vet", "find_animals", Map.of("name", "R", "limit", 99));
    assertThat(answer).containsEntry("isError", true);
    assertThat(texts(answer).toString()).contains("name").contains("limit");
    answer = call("vet", "find_animals", Map.of("name", "Rex", "nick", "x"));
    assertThat(answer).containsEntry("isError", true);
    assertThat(texts(answer).toString()).contains("nick");
  }

  @Test
  void anAssistantReadsOnlyWhatIsMeantForIt() throws Exception {
    fails("vet", "say", Map.of("name", "tool"), "DAY_FULL: The day is full", "{\"next\":\"2027-01-04\"}");
    fails("vet", "say", Map.of("name", "status"), "Somebody was faster");
    fails("vet", "say", Map.of("name", "server"), "Internal error");
    fails("vet", "say", Map.of("name", "bug"), "Internal error");
    assertThat(texts(call("vet", "say", Map.of("name", "request")))).doesNotContain("Internal error");
    // (a result that does not fit its model)
    fails("vet", "find_animals", Map.of("name", "wrong"), "Internal error");
    fails("vet", "find_animals", Map.of("name", "nothing"), "Internal error");
  }

  // ── Rights ────────────────────────────────────────────────────────────────

  @Test
  void rolesDecide() throws Exception {
    assertThat(texts(call("vet", "delete_owner", Map.of()))).containsExactly("deleted");
    Map<String, Object> refused = call("guest", "delete_owner", Map.of());
    assertThat(refused).containsEntry("isError", true);
    assertThat(texts(refused).toString()).contains("ARBAC_INSUFFICIENT_PRIVILEGES");
  }

  @Test
  void soDoesSpringSecurity() throws Exception {
    assertThat(texts(call("vet", "for_vets", Map.of()))).containsExactly("ok");
    fails("guest", "for_vets", Map.of(), "Access denied");
  }
}
