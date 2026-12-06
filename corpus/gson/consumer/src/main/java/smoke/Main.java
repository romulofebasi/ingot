package smoke;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import java.lang.module.ModuleDescriptor;
import java.lang.module.ModuleFinder;
import java.nio.file.Path;

public final class Main {
    public static void main(String[] args) throws Exception {
        JsonObject o = new JsonObject();
        o.addProperty("name", "ingot");
        o.addProperty("stars", 5);
        // The jar Ingot compiled must carry gson's own module descriptor, from its
        // src/main/java/module-info.java, not only an Automatic-Module-Name.
        Path jar = Path.of(Gson.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        ModuleDescriptor d = ModuleFinder.of(jar).findAll().iterator().next().descriptor();
        System.out.println(new Gson().toJson(o) + " " + d.name() + " automatic=" + d.isAutomatic());
    }
}
