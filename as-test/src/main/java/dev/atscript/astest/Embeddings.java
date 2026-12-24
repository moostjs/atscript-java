package dev.atscript.astest;

import dev.atscript.AtJson;
import dev.atscript.astest.models.*;
import dev.atscript.db.Database;
import dev.atscript.db.Embedding;
import dev.atscript.db.ReadRules;
import dev.atscript.spring.AtTableController;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.springframework.context.annotation.Primary;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Tables searched by meaning, with the answers of the model the tests keep in a file. */
final class Embeddings {
  /** (the server runs in {@code packages/db-ops}) */
  private static final Path KNOWN = Path.of("../test-utils/.embedding-cache.json");

  private static final Embedding CACHED =
      (text, table, index) -> {
        List<?> found = (List<?>) Known.ALL.get(key(text));
        if (found == null) {
          throw Request.refusal(503, "No embedding is kept for \"" + text + "\"");
        }
        return found.stream().mapToDouble(n -> ((Number) n).doubleValue()).toArray();
      };

  private Embeddings() {}

  private static final class Known {
    static final Map<?, ?> ALL = read();

    private static Map<?, ?> read() {
      try {
        return (Map<?, ?>) AtJson.parse(Files.readString(KNOWN));
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
    }
  }

  private static String key(String text) {
    try {
      byte[] of = ("text-embedding-3-small:1536:" + text).getBytes(StandardCharsets.UTF_8);
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(of));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  @Primary
  @RestController
  @RequestMapping("/db/articles")
  static class ArticleController extends AtTableController<Article> {
    ArticleController(Database database) {
      super(Article.TYPE, database);
    }

    @Override
    protected Embedding embedding() {
      return CACHED;
    }
  }

  @RestController
  @RequestMapping("/db/vec_notes")
  static class VecNoteController extends AtTableController<VecNote> {
    VecNoteController(Database database) {
      super(VecNote.TYPE, database);
    }

    @Override
    protected Embedding embedding() {
      return CACHED;
    }
  }

  @RestController
  @RequestMapping("/db/sc-articles")
  static class ScArticleController extends AtTableController<Article> {
    ScArticleController(Database database) {
      super(Article.TYPE, database);
    }

    @Override
    protected Embedding embedding() {
      return (text, table, index) -> {
        Traces.add("embed", "name", index);
        return CACHED.of(text, table, index);
      };
    }

    @Override
    protected ReadRules rules() {
      return Rules.of();
    }
  }

  /** The text searched for is an angle in degrees. */
  @RestController
  @RequestMapping("/db/si-swatches")
  static class SiSwatchController extends AtTableController<SiSwatch> {
    SiSwatchController(Database database) {
      super(SiSwatch.TYPE, database);
    }

    @Override
    protected Embedding embedding() {
      return (text, table, index) -> {
        double angle = Math.toRadians(Double.parseDouble(text));
        return new double[] {Math.cos(angle), Math.sin(angle), 0, 0};
      };
    }
  }
}
