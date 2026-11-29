package br.com.febasi.ingot.source;

/** A package identity (ADR-0002) and the git URL used to fetch it. */
public record PackageRef(String path, String url) {}
