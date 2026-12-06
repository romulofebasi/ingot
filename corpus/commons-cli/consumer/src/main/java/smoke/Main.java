package smoke;

import org.apache.commons.cli.CommandLine;
import org.apache.commons.cli.DefaultParser;
import org.apache.commons.cli.Options;

public final class Main {
    public static void main(String[] args) throws Exception {
        Options options = new Options().addOption("v", "verbose", false, "verbose");
        CommandLine line = new DefaultParser().parse(options, new String[] {"-v"});
        System.out.println("verbose=" + line.hasOption("verbose"));
    }
}
