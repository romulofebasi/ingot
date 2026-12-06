package smoke;

import com.google.gson.Gson;
import com.google.gson.JsonObject;

public final class Main {
    public static void main(String[] args) {
        JsonObject o = new JsonObject();
        o.addProperty("name", "ingot");
        o.addProperty("stars", 5);
        System.out.println(new Gson().toJson(o));
    }
}
