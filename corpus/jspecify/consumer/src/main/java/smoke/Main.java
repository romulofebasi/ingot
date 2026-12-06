package smoke;

import java.lang.module.ModuleDescriptor;
import java.lang.module.ModuleFinder;
import java.nio.file.Path;
import org.jspecify.annotations.NullMarked;

@NullMarked
public final class Main {
    public static void main(String[] args) throws Exception {
        // The jar Ingot compiled must carry the library's own module descriptor, not only an
        // Automatic-Module-Name. (A modular consumer would show it directly, but a root package
        // with module-info.java does not compile in standalone mode yet: ING-110, #215.)
        Path jar = Path.of(NullMarked.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        ModuleDescriptor d = ModuleFinder.of(jar).findAll().iterator().next().descriptor();
        System.out.println(d.name() + " automatic=" + d.isAutomatic());
    }
}
