package ca.uwaterloo.ursa.mapreduce;

import org.apache.hadoop.conf.Configuration;
import org.apache.hadoop.fs.FileStatus;
import org.apache.hadoop.fs.FileSystem;
import org.apache.hadoop.fs.Path;
import org.apache.hadoop.io.LongWritable;
import org.apache.hadoop.io.Text;
import org.apache.hadoop.mapreduce.Counters;
import org.apache.hadoop.mapreduce.Job;
import org.apache.hadoop.mapreduce.Mapper;
import org.apache.hadoop.mapreduce.Reducer;
import org.apache.hadoop.mapreduce.TaskCounter;
import org.apache.hadoop.mapreduce.lib.input.FileInputFormat;
import org.apache.hadoop.mapreduce.lib.output.FileOutputFormat;
import org.apache.hadoop.mapreduce.lib.output.TextOutputFormat;
import org.apache.hadoop.util.LineReader;
import org.apache.log4j.Logger;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.*;

// code shared by PairsPMI and StripesPMI: tokenizer, job 1 (line counts), side data loading, metrics
public final class PmiSupport {
  private static final Logger LOG = Logger.getLogger(PmiSupport.class);

  // a token never contains an underscore, so this key cannot collide with a real token
  public static final String LINES_KEY = "ursa_job1_lines_key";
  public static final String CONF_THRESHOLD = "pmi.threshold";
  public static final String CONF_MAX_TOKENS = "pmi.maxTokens";
  public static final String CONF_WINDOW = "pmi.window";
  public static final String CONF_TEMPDIR = "pmi.tempdir";

  private PmiSupport() {
  }

  // replaces the Bespin tokenizer: split on non-alphanumerics and lowercase
  public static List<String> tokenize(String line) {
    List<String> tokens = new ArrayList<>();
    StringBuilder current = new StringBuilder();
    for (int i = 0; i < line.length(); i++) {
      char c = line.charAt(i);
      if (Character.isLetterOrDigit(c)) {
        current.append(Character.toLowerCase(c));
      } else if (current.length() > 0) {
        tokens.add(current.toString());
        current.setLength(0);
      }
    }
    if (current.length() > 0) {
      tokens.add(current.toString());
    }
    return tokens;
  }

  // adapted from course A1: the first maxTokens tokens of a line, duplicates removed, order of first occurrence kept
  public static List<String> uniqueLeadingTokens(String line, int maxTokens) {
    List<String> tokens = tokenize(line);
    int tokensPerLine = Math.min(tokens.size(), maxTokens);
    return new ArrayList<>(new LinkedHashSet<>(tokens.subList(0, tokensPerLine)));
  }

  // true if the words at these positions may be paired (window 0 means the whole line)
  public static boolean inWindow(int leftPosition, int rightPosition, int window) {
    return window <= 0 || Math.abs(leftPosition - rightPosition) <= window;
  }

  public static double pmi(long pairCount, long leftCount, long rightCount, long totalLines) {
    double px = (double) leftCount / totalLines;
    double py = (double) rightCount / totalLines;
    double pxy = (double) pairCount / totalLines;
    return Math.log10(pxy / (px * py));
  }

  // adapted from course A1 ReducerJob2.setup: loads the job 1 output (token to line count, plus the total)
  public static Map<String, Long> loadCounts(Configuration conf, Path job1Dir) throws IOException {
    Map<String, Long> counts = new HashMap<>();
    FileSystem fs = job1Dir.getFileSystem(conf);
    for (FileStatus file : fs.listStatus(job1Dir)) {
      if (!file.getPath().getName().startsWith("part-r-")) {
        continue;
      }
      try (LineReader reader = new LineReader(fs.open(file.getPath()))) {
        Text line = new Text();
        while (reader.readLine(line) > 0) {
          String[] parts = line.toString().split("\\t");
          counts.put(parts[0], Long.parseLong(parts[1]));
        }
      }
    }
    return counts;
  }

  public static long totalLines(Map<String, Long> counts) {
    Long total = counts.get(LINES_KEY);
    return total == null ? 0 : total;
  }

  // adapted from course A1 MapperJob1: one count per distinct token per line, plus one per line
  private static final class MapperJob1 extends Mapper<LongWritable, Text, Text, LongWritable> {
    private static final LongWritable ONE = new LongWritable(1);
    private static final Text LINES = new Text(LINES_KEY);
    private static final Text WORD = new Text();
    private int maxTokens;

    @Override
    public void setup(Context context) {
      maxTokens = context.getConfiguration().getInt(CONF_MAX_TOKENS, 40);
    }

    @Override
    public void map(LongWritable key, Text value, Context context)
        throws IOException, InterruptedException {
      for (String word : uniqueLeadingTokens(value.toString(), maxTokens)) {
        WORD.set(word);
        context.write(WORD, ONE);
      }
      context.write(LINES, ONE);
    }
  }

  // adapted from course A1 CombinerJob1 and ReducerJob1 (identical sums, so one class serves both)
  private static final class SumReducerJob1 extends Reducer<Text, LongWritable, Text, LongWritable> {
    private static final LongWritable SUM = new LongWritable();

    @Override
    public void reduce(Text key, Iterable<LongWritable> values, Context context)
        throws IOException, InterruptedException {
      long sum = 0;
      for (LongWritable value : values) {
        sum += value.get();
      }
      SUM.set(sum);
      context.write(key, SUM);
    }
  }

  // runs job 1 and returns it so the caller can read its counters
  public static Job runJob1(Configuration conf, Class<?> toolClass, String input, String tempDir, int maxTokens)
      throws Exception {
    Job job = Job.getInstance(conf);
    job.getConfiguration().setInt("mapred.max.split.size", 1024 * 1024 * 32);
    job.getConfiguration().setInt(CONF_MAX_TOKENS, maxTokens);
    job.setJobName(toolClass.getSimpleName() + "-Job1");
    job.setJarByClass(toolClass);

    Path tempPath = new Path(tempDir);
    tempPath.getFileSystem(conf).delete(tempPath, true);

    FileInputFormat.setInputPaths(job, new Path(input));
    FileOutputFormat.setOutputPath(job, tempPath);

    job.setMapOutputKeyClass(Text.class);
    job.setMapOutputValueClass(LongWritable.class);
    job.setOutputKeyClass(Text.class);
    job.setOutputValueClass(LongWritable.class);
    job.setOutputFormatClass(TextOutputFormat.class);

    job.setMapperClass(MapperJob1.class);
    job.setCombinerClass(SumReducerJob1.class);
    job.setReducerClass(SumReducerJob1.class);

    if (!job.waitForCompletion(true)) {
      throw new IOException("job 1 failed");
    }
    return job;
  }

  // one job's counters as a json object
  public static String countersJson(Job job, double seconds) throws IOException {
    Counters counters = job.getCounters();
    return String.format(
        "{\"wall_seconds\":%.3f,\"MAP_OUTPUT_RECORDS\":%d,\"MAP_OUTPUT_BYTES\":%d,"
            + "\"MAP_OUTPUT_MATERIALIZED_BYTES\":%d,\"COMBINE_INPUT_RECORDS\":%d,"
            + "\"COMBINE_OUTPUT_RECORDS\":%d,\"REDUCE_SHUFFLE_BYTES\":%d,\"REDUCE_INPUT_RECORDS\":%d,"
            + "\"REDUCE_OUTPUT_RECORDS\":%d}",
        seconds,
        counters.findCounter(TaskCounter.MAP_OUTPUT_RECORDS).getValue(),
        counters.findCounter(TaskCounter.MAP_OUTPUT_BYTES).getValue(),
        counters.findCounter(TaskCounter.MAP_OUTPUT_MATERIALIZED_BYTES).getValue(),
        counters.findCounter(TaskCounter.COMBINE_INPUT_RECORDS).getValue(),
        counters.findCounter(TaskCounter.COMBINE_OUTPUT_RECORDS).getValue(),
        counters.findCounter(TaskCounter.REDUCE_SHUFFLE_BYTES).getValue(),
        counters.findCounter(TaskCounter.REDUCE_INPUT_RECORDS).getValue(),
        counters.findCounter(TaskCounter.REDUCE_OUTPUT_RECORDS).getValue());
  }

  // writes the json for both jobs of a tool to a local file; a label becomes the "input" field
  public static void writeMetrics(String metricsPath, String label, String tool, String job1Json, String job2Json)
      throws IOException {
    String input = label == null ? "" : "\"input\":\"" + label.replace("\\", "\\\\").replace("\"", "\\\"") + "\",";
    String json = "{" + input + "\"tool\":\"" + tool + "\",\"job1\":" + job1Json + ",\"job2\":" + job2Json + "}\n";
    Files.write(Paths.get(metricsPath), json.getBytes(StandardCharsets.UTF_8));
    LOG.info("Metrics written to " + metricsPath);
  }
}
