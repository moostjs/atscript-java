package dev.atscript.auth.spring;

/** Whether a browser the user has shown a second factor in needs none for some time. */
public enum TrustDevices {
  /** It is asked for each time. */
  NO,

  /** The user says so. */
  ASK,

  /** Always. */
  ALWAYS
}
