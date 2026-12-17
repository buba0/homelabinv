package dev.homelabinv.core.config;

/** Who opens the pool; decides the Hikari pool size (SPEC tech stack table). */
public enum PoolPurpose {
  DESKTOP(4),
  AGENT(4),
  CLI(2);

  private final int poolSize;

  PoolPurpose(int poolSize) {
    this.poolSize = poolSize;
  }

  public int poolSize() {
    return poolSize;
  }
}
