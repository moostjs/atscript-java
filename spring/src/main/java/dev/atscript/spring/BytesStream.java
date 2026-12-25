package dev.atscript.spring;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import java.io.ByteArrayInputStream;

/** The body of a request that is all there. */
final class BytesStream extends ServletInputStream {
  private final ByteArrayInputStream in;

  BytesStream(byte[] body) {
    in = new ByteArrayInputStream(body);
  }

  @Override
  public int read() {
    return in.read();
  }

  @Override
  public int read(byte[] into, int from, int count) {
    return in.read(into, from, count);
  }

  @Override
  public int available() {
    return in.available();
  }

  @Override
  public boolean isFinished() {
    return in.available() == 0;
  }

  @Override
  public boolean isReady() {
    return true;
  }

  @Override
  public void setReadListener(ReadListener listener) {
    throw new IllegalStateException("The body has been read already");
  }
}
