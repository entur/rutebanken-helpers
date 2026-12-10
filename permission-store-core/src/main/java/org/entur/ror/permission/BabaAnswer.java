package org.entur.ror.permission;

/** What an adapter got from Baba, the HTTP status and the body text, before {@link BabaWireFormat} reads it. */
public record BabaAnswer(int status, String body) {}
