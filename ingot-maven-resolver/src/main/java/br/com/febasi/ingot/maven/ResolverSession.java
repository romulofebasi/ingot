package br.com.febasi.ingot.maven;

import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.manifest.MavenRepository;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.eclipse.aether.RepositorySystem;
import org.eclipse.aether.RepositorySystemSession;
import org.eclipse.aether.artifact.Artifact;
import org.eclipse.aether.collection.CollectRequest;
import org.eclipse.aether.graph.Dependency;
import org.eclipse.aether.graph.DependencyNode;
import org.eclipse.aether.repository.RemoteRepository;
import org.eclipse.aether.repository.RepositoryPolicy;
import org.eclipse.aether.resolution.ArtifactRequest;
import org.eclipse.aether.resolution.ArtifactResolutionException;
import org.eclipse.aether.resolution.DependencyRequest;
import org.eclipse.aether.resolution.DependencyResolutionException;
import org.eclipse.aether.spi.connector.transport.TransporterFactory;
import org.eclipse.aether.supplier.RepositorySystemSupplier;
import org.eclipse.aether.supplier.SessionBuilderSupplier;
import org.eclipse.aether.transport.jdk.JdkTransporterFactory;
import org.eclipse.aether.util.repository.AuthenticationBuilder;

/**
 * One Maven Resolver session over {@code $INGOT_HOME/maven/repository}
 * (docs/maven-artifacts.md#how-resolution-works). It is created only when the lock does not
 * answer alone, so a locked build never loads Maven Resolver.
 *
 * <ul>
 *   <li>The system comes from {@link RepositorySystemSupplier}, without Sisu or Guice, with the
 *       JDK HTTP transport (and the file transport the supplier adds) instead of Apache HttpClient.
 *   <li>Checksums are verified and a mismatch or a missing checksum fails ({@code fail}).
 *   <li>Only releases are resolved; snapshots are disabled on every repository.
 *   <li>Repositories declared in POMs are ignored: only the root manifest chooses where
 *       artifacts come from.
 *   <li>Processes that share the home coordinate through file locks.
 * </ul>
 */
final class ResolverSession implements AutoCloseable {
    private final RepositorySystem system;
    private final RepositorySystemSession.CloseableSession session;
    private final List<RemoteRepository> remotes;

    ResolverSession(Path localRepository, List<MavenRepository> repositories, Credentials credentials, boolean offline) {
        this.remotes = remotes(repositories, credentials);
        RepositorySystemSupplier supplier = new RepositorySystemSupplier() {
            @Override
            protected Map<String, TransporterFactory> createTransporterFactories() {
                // The supplier's own map adds Apache HttpClient, which this module does not ship.
                Map<String, TransporterFactory> out = new HashMap<>();
                out.put(JdkTransporterFactory.NAME, new JdkTransporterFactory(getChecksumExtractor(), getPathProcessor()));
                return out;
            }
        };
        this.system = supplier.get();
        RepositorySystemSession.SessionBuilder builder = new SessionBuilderSupplier(system).get();
        Map<String, String> properties = new HashMap<>();
        // Profile activation and interpolation in POMs see the JDK, as under Maven; not the environment.
        System.getProperties().forEach((k, v) -> properties.put(String.valueOf(k), String.valueOf(v)));
        this.session = builder
                .withLocalRepositoryBaseDirectories(localRepository)
                .setOffline(offline)
                .setChecksumPolicy(RepositoryPolicy.CHECKSUM_POLICY_FAIL)
                .setIgnoreArtifactDescriptorRepositories(true)
                .setSystemProperties(properties)
                .setConfigProperty("aether.syncContext.named.factory", "file-lock")
                .setConfigProperty("aether.syncContext.named.nameMapper", "file-gav")
                .setConfigProperty("aether.connector.http.preemptiveAuth", false)
                // Breadth-first collection reads the POMs of one level in parallel; the result is
                // the same graph as the depth-first default.
                .setConfigProperty("aether.dependencyCollector.impl", "bf")
                .build();
    }

    private static List<RemoteRepository> remotes(List<MavenRepository> repositories, Credentials credentials) {
        List<RemoteRepository> out = new ArrayList<>();
        for (MavenRepository r : repositories) {
            RemoteRepository.Builder b = new RemoteRepository.Builder(r.id(), "default", r.url())
                    .setReleasePolicy(new RepositoryPolicy(true, RepositoryPolicy.UPDATE_POLICY_DAILY, RepositoryPolicy.CHECKSUM_POLICY_FAIL))
                    .setSnapshotPolicy(new RepositoryPolicy(false, RepositoryPolicy.UPDATE_POLICY_NEVER, RepositoryPolicy.CHECKSUM_POLICY_FAIL));
            Optional<Credentials.Login> login = credentials.find(r.id());
            if (login.isPresent()) {
                URI uri = URI.create(r.url());
                if (!"https".equalsIgnoreCase(uri.getScheme()) && !loopback(uri.getHost())) {
                    throw new IngotException("maven repository \"" + r.id() + "\" uses plain http to " + uri.getHost()
                            + " and has credentials; credentials are sent over http only to a loopback address. Use https.");
                }
                b.setAuthentication(new AuthenticationBuilder().addUsername(login.get().username())
                        .addPassword(login.get().password()).build());
            }
            out.add(b.build());
        }
        return out;
    }

    private static boolean loopback(String host) {
        if (host == null) {
            return false;
        }
        String h = host.toLowerCase(Locale.ROOT);
        if (h.equals("localhost")) {
            return true;
        }
        // Only a literal address is checked; a name is never resolved for this decision.
        if (!h.matches("[0-9.]+|\\[[0-9a-f:.]+\\]")) {
            return false;
        }
        try {
            return InetAddress.getByName(h.startsWith("[") ? h.substring(1, h.length() - 1) : h).isLoopbackAddress();
        } catch (UnknownHostException e) {
            return false;
        }
    }

    /** Collects and resolves the graph of {@code dependencies}, every scope included. */
    DependencyNode resolve(List<Dependency> dependencies) {
        CollectRequest collect = new CollectRequest(dependencies, List.of(), remotes);
        try {
            return system.resolveDependencies(session, new DependencyRequest(collect, null)).getRoot();
        } catch (DependencyResolutionException e) {
            throw failure(e);
        }
    }

    /** Downloads one artifact of a known version, when the lock answers but the file is missing. */
    Path download(Artifact artifact) {
        try {
            return system.resolveArtifact(session, new ArtifactRequest(artifact, remotes, null)).getArtifact().getPath();
        } catch (ArtifactResolutionException e) {
            throw failure(e);
        }
    }

    private IngotException failure(Exception e) {
        Set<String> messages = new LinkedHashSet<>();
        boolean unauthorized = false;
        for (Throwable t = e; t != null; t = t.getCause()) {
            collect(t, messages);
            for (Throwable s : t.getSuppressed()) {
                collect(s, messages);
            }
        }
        for (String m : messages) {
            unauthorized |= m.contains("401") || m.contains("403");
        }
        StringBuilder sb = new StringBuilder(String.join("; ", messages));
        if (unauthorized) {
            sb.append(". A repository refused the request: its credentials come from ");
            List<String> hints = new ArrayList<>();
            for (RemoteRepository r : remotes) {
                hints.add(Credentials.variable(r.getId(), "USERNAME") + " and " + Credentials.variable(r.getId(), "PASSWORD"));
            }
            sb.append(String.join(", or ", hints)).append(", or the credentials file (docs/maven-artifacts.md#credentials)");
        }
        return new IngotException(sb.toString(), e);
    }

    private static void collect(Throwable t, Set<String> out) {
        if (t.getMessage() != null && !t.getMessage().isBlank()) {
            out.add(t.getMessage().strip());
        }
    }

    @Override
    public void close() {
        try {
            session.close();
        } finally {
            system.shutdown();
        }
    }
}
