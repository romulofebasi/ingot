package br.com.febasi.ingot.manifest;

import java.util.List;

/**
 * The {@code [workspace]} table of a root manifest (ADR-0016): a repository with several
 * packages, each in its own subdirectory, resolved together into one lock.
 *
 * @param repository the repository path the members are published from; member {@code lib} has
 *     the identity {@code <repository>/lib}
 * @param members the member subdirectories, in declaration order
 */
public record WorkspaceInfo(String repository, List<String> members) {
    public WorkspaceInfo {
        members = List.copyOf(members);
    }

    /** The package path of the member in {@code subdir}. */
    public String memberPath(String subdir) {
        return repository + "/" + subdir;
    }
}
