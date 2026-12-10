package ca.uwaterloo.ursa.mapreduce;

import org.apache.hadoop.conf.Configured;
import org.apache.hadoop.fs.Path;
import org.apache.hadoop.io.LongWritable;
import org.apache.hadoop.io.Text;
import org.apache.hadoop.mapreduce.Job;
import org.apache.hadoop.mapreduce.Mapper;
import org.apache.hadoop.mapreduce.Reducer;
import org.apache.hadoop.mapreduce.lib.input.FileInputFormat;
import org.apache.hadoop.mapreduce.lib.output.FileOutputFormat;
import org.apache.hadoop.mapreduce.lib.output.TextOutputFormat;
import org.apache.hadoop.util.Tool;
import org.apache.hadoop.util.ToolRunner;
import org.apache.log4j.Logger;
import org.kohsuke.args4j.CmdLineException;
import org.kohsuke.args4j.CmdLineParser;
import org.kohsuke.args4j.Option;
import org.kohsuke.args4j.ParserProperties;
import tl.lin.data.pair.PairOfStrings;

import java.io.IOException;
import java.util.List;
import java.util.Map;

// adapted from course A1 PairsPMI
// output lines: x TAB y TAB pmi TAB cooccurrence_count (one line per ordered pair)
public class PairsPMI extends Configured implements Tool {
  private static final Logger LOG = Logger.getLogger(PairsPMI.class);

  // adapted from course A1 PairsPMI.MapperJob2: emits ((x, y), 1) for every ordered pair of distinct tokens in a line
  private static final class MapperJob2 extends Mapper<LongWritable, Text, PairOfStrings, LongWritable> {
    private static final LongWritable ONE = new LongWritable(1);
    private static final PairOfStrings PAIR = new PairOfStrings();
    private int maxTokens;
    private int window;

    @Override
    public void setup(Context context) {
      maxTokens = context.getConfiguration().getInt(PmiSupport.CONF_MAX_TOKENS, 40);
      window = context.getConfiguration().getInt(PmiSupport.CONF_WINDOW, 0);
    }

    @Override
    public void map(LongWritable key, Text value, Context context)
        throws IOException, InterruptedException {
      List<String> words = PmiSupport.uniqueLeadingTokens(value.toString(), maxTokens);

      for (int i = 0; i < words.size(); i++) {
        for (int j = i + 1; j < words.size(); j++) {
          if (!PmiSupport.inWindow(i, j, window)) {
            continue;
          }
          PAIR.set(words.get(i), words.get(j));
          context.write(PAIR, ONE);

          PAIR.set(words.get(j), words.get(i));
          context.write(PAIR, ONE);
        }
      }
    }
  }

  // adapted from course A1 PairsPMI.CombinerJob2: sums partial pair counts on the map side
  private static final class CombinerJob2
      extends Reducer<PairOfStrings, LongWritable, PairOfStrings, LongWritable> {
    private static final LongWritable COMBINED_COUNT = new LongWritable();

    @Override
    public void reduce(PairOfStrings key, Iterable<LongWritable> values, Context context)
        throws IOException, InterruptedException {
      long sum = 0;
      for (LongWritable value : values) {
        sum += value.get();
      }
      COMBINED_COUNT.set(sum);
      context.write(key, COMBINED_COUNT);
    }
  }

  // adapted from course A1 PairsPMI.ReducerJob2: sums the pair count and computes the pmi from job 1 side data
  private static final class ReducerJob2 extends Reducer<PairOfStrings, LongWritable, Text, Text> {
    private static final Text LEFT = new Text();
    private static final Text OUTPUT_VALUE = new Text();
    private Map<String, Long> wordCount;
    private long totalLines;
    private int threshold;

    @Override
    public void setup(Context context) throws IOException, InterruptedException {
      threshold = context.getConfiguration().getInt(PmiSupport.CONF_THRESHOLD, 0);
      Path job1Dir = new Path(context.getConfiguration().get(PmiSupport.CONF_TEMPDIR));
      wordCount = PmiSupport.loadCounts(context.getConfiguration(), job1Dir);
      totalLines = PmiSupport.totalLines(wordCount);
    }

    @Override
    public void reduce(PairOfStrings key, Iterable<LongWritable> values, Context context)
        throws IOException, InterruptedException {
      long pairCount = 0;
      for (LongWritable value : values) {
        pairCount += value.get();
      }

      if (pairCount < threshold) {
        return;
      }

      Long leftCount = wordCount.get(key.getLeftElement());
      Long rightCount = wordCount.get(key.getRightElement());

      // pmi is undefined without the counts from job 1
      if (leftCount == null || rightCount == null || totalLines == 0) {
        return;
      }

      double pmi = PmiSupport.pmi(pairCount, leftCount, rightCount, totalLines);
      LEFT.set(key.getLeftElement());
      OUTPUT_VALUE.set(key.getRightElement() + "\t" + pmi + "\t" + pairCount);
      context.write(LEFT, OUTPUT_VALUE);
    }
  }

  public PairsPMI() {
  }

  private static final class Args {
    @Option(name = "--input", aliases = {"-input"}, metaVar = "[path]", required = true, usage = "input path")
    String input;

    @Option(name = "--output", aliases = {"-output"}, metaVar = "[path]", required = true, usage = "output path")
    String output;

    @Option(name = "--tempdir", aliases = {"-tempdir"}, metaVar = "[path]", usage = "where job 1 writes its counts")
    String tempDir = "ursa-pmi-temp";

    @Option(name = "--reducers", aliases = {"-reducers"}, metaVar = "[num]", usage = "number of reducers")
    int numReducers = 1;

    @Option(name = "--threshold", aliases = {"-threshold"}, metaVar = "[num]", usage = "minimum co-occurrence count")
    int threshold = 10;

    @Option(name = "--window", aliases = {"-window"}, metaVar = "[num]", usage = "pair only tokens at most this far apart (0 = whole line)")
    int window = 0;

    @Option(name = "--maxTokens", aliases = {"-maxTokens"}, metaVar = "[num]", usage = "only the first N tokens of each line are used")
    int maxTokens = 40;

    @Option(name = "--metrics", aliases = {"-metrics"}, metaVar = "[path]", usage = "optional local file for timing and counters as json")
    String metrics;

    @Option(name = "--label", aliases = {"-label"}, metaVar = "[text]", usage = "value of the \"input\" field in the metrics file (omitted when not given)")
    String label;
  }

  @Override
  public int run(String[] argv) throws Exception {
    final Args args = new Args();
    CmdLineParser parser = new CmdLineParser(args, ParserProperties.defaults().withUsageWidth(100));

    try {
      parser.parseArgument(argv);
    } catch (CmdLineException e) {
      LOG.error(e.getMessage());
      parser.printUsage(System.err);
      return -1;
    }

    LOG.info("Tool name: " + PairsPMI.class.getSimpleName());
    LOG.info(" - input path: " + args.input);
    LOG.info(" - output path: " + args.output);
    LOG.info(" - temp path: " + args.tempDir);
    LOG.info(" - num reducers: " + args.numReducers);
    LOG.info(" - threshold: " + args.threshold);
    LOG.info(" - window: " + args.window);
    LOG.info(" - max tokens: " + args.maxTokens);

    // Job 1
    LOG.info("Starting Job 1");
    long startTime = System.currentTimeMillis();
    Job job1 = PmiSupport.runJob1(getConf(), PairsPMI.class, args.input, args.tempDir, args.maxTokens);
    double job1Seconds = (System.currentTimeMillis() - startTime) / 1000.0;
    LOG.info("Job 1 finished in " + job1Seconds + " seconds");

    // Job 2
    LOG.info("Starting Job 2");
    Job job2 = Job.getInstance(getConf());
    job2.getConfiguration().setInt("mapred.max.split.size", 1024 * 1024 * 32);
    job2.getConfiguration().setInt(PmiSupport.CONF_THRESHOLD, args.threshold);
    job2.getConfiguration().setInt(PmiSupport.CONF_MAX_TOKENS, args.maxTokens);
    job2.getConfiguration().setInt(PmiSupport.CONF_WINDOW, args.window);
    job2.getConfiguration().set(PmiSupport.CONF_TEMPDIR, args.tempDir);
    job2.setJobName(PairsPMI.class.getSimpleName() + "-Job2");
    job2.setJarByClass(PairsPMI.class);

    Path outputPath = new Path(args.output);
    outputPath.getFileSystem(getConf()).delete(outputPath, true);

    job2.setNumReduceTasks(args.numReducers);

    // job 2 reads the same input again; job 1 output is side data read in the reducer setup
    FileInputFormat.setInputPaths(job2, new Path(args.input));
    FileOutputFormat.setOutputPath(job2, outputPath);

    job2.setMapOutputKeyClass(PairOfStrings.class);
    job2.setMapOutputValueClass(LongWritable.class);
    job2.setOutputKeyClass(Text.class);
    job2.setOutputValueClass(Text.class);
    job2.setOutputFormatClass(TextOutputFormat.class);

    job2.setMapperClass(MapperJob2.class);
    job2.setCombinerClass(CombinerJob2.class);
    job2.setReducerClass(ReducerJob2.class);

    startTime = System.currentTimeMillis();
    if (!job2.waitForCompletion(true)) {
      return 1;
    }
    double job2Seconds = (System.currentTimeMillis() - startTime) / 1000.0;
    LOG.info("Job 2 finished in " + job2Seconds + " seconds");

    if (args.metrics != null) {
      PmiSupport.writeMetrics(args.metrics, args.label, "pairs", PmiSupport.countersJson(job1, job1Seconds),
          PmiSupport.countersJson(job2, job2Seconds));
    }
    return 0;
  }

  /**
   * Dispatches command-line arguments to the tool via the {@code ToolRunner}.
   */
  public static void main(String[] args) throws Exception {
    System.exit(ToolRunner.run(new PairsPMI(), args));
  }
}
