package smoke;

import java.util.Map;
import org.apache.commons.text.StringSubstitutor;

public final class Main {
    public static void main(String[] args) {
        System.out.println(StringSubstitutor.replace("Hello ${name}", Map.of("name", "Ingot")));
    }
}
