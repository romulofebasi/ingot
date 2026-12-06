package smoke;

import com.google.common.jimfs.Configuration;
import com.google.common.jimfs.Jimfs;
import java.nio.file.FileSystem;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.spi.FileSystemProvider;

public final class Main {
    public static void main(String[] args) throws Exception {
        // The provider is registered by the service file AutoService generates at compile time.
        boolean installed = FileSystemProvider.installedProviders().stream()
                .anyMatch(p -> p.getScheme().equals("jimfs"));
        try (FileSystem fs = Jimfs.newFileSystem(Configuration.unix())) {
            Path file = fs.getPath("/hello.txt");
            Files.writeString(file, "hello");
            System.out.println("jimfs provider " + (installed ? "installed" : "missing") + ", read: " + Files.readString(file));
        }
    }
}
