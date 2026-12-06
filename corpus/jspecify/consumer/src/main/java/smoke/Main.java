package smoke;

import java.lang.module.ModuleDescriptor;
import java.lang.module.ModuleFinder;
import java.nio.file.Path;
import org.jspecify.annotations.NullMarked;

@NullMarked
public final class Main {
    public static void main(String[] args) throws Exception {
        // This consumer is a module that requires org.jspecify, so it compiles only when the jar
        // Ingot built is that module. `ingot run` starts it on the class path, so the descriptor
        // is read from the jar: the library's own, not only an Automatic-Module-Name.
        Path jar = Path.of(NullMarked.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        ModuleDescriptor d = ModuleFinder.of(jar).findAll().iterator().next().descriptor();
        System.out.println(d.name() + " automatic=" + d.isAutomatic());
    }
}
