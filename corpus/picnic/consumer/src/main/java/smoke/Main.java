package smoke;

import com.jakewharton.picnic.Table;

public final class Main {
    public static void main(String[] args) {
        Table table = new Table.Builder().build();
        System.out.println(table.getRows().isEmpty() ? "a table" : "rows");
    }
}
