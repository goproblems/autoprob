package autoprob.katastruct;

import java.awt.*;
import java.util.List;

import autoprob.go.Intersection;
import autoprob.go.Node;
import com.google.gson.annotations.Expose;
import com.google.gson.annotations.SerializedName;

public class KataQuery {
    public Integer priority;

	@SerializedName("id")
	@Expose
	public String id;
	@SerializedName("initialStones")
	@Expose
	public List<List<String>> initialStones = null;
	@SerializedName("moves")
	@Expose
	public List<List<String>> moves = null;

	@SerializedName("rules")
	@Expose
	public String rules = "tromp-taylor";

	@SerializedName("initialPlayer")
	@Expose
	public String initialPlayer = "B";
	
	@SerializedName("komi")
	@Expose
	public Double komi;
	
	public Boolean includeOwnership;
	public Boolean includeOwnershipStdev;
	public Boolean includeMovesOwnership;
	public Boolean includeMovesOwnershipStdev;
	public Boolean includePolicy;
	public Boolean includePVVisits;
	public Boolean includeNoResultValue;
	public Integer analysisPVLen;

    public Double reportDuringSearchEvery;

	@SerializedName("maxVisits")
	@Expose
	public Integer maxVisits;

	@SerializedName("rootPolicyTemperature")
	@Expose
	public Double rootPolicyTemperature;

	@SerializedName("boardXSize")
	@Expose
	public Integer boardXSize = 19;

	@SerializedName("boardYSize")
	@Expose
	public Integer boardYSize = 19;
	
	@SerializedName("analyzeTurns")
	@Expose
	public List<Integer> analyzeTurns = null;

	@SerializedName("allowMoves")
	@Expose
	public List<AllowMove> allowMoves = null;

	// avoidMoves (list of dicts): moves the search may not explore for a player until a ply.
	// katago takes either this or allowMoves, never both
	@SerializedName("avoidMoves")
	@Expose
	public List<AllowMove> avoidMoves = null;

	@SerializedName("focusMoves")
	@Expose
	public List<String> focusMoves = null;
	public List<Double> focusWeights;
	public Double focusProb;

	// overrideSettings (object): Optional. Specify any number of "paramName":value entries in this object to override those params from command line CONFIG_FILE for this query. Most search parameters can be overriden: cpuctExploration, winLossUtilityFactor, etc.
	// just support: humanSLProfile (string). Set the human-like play that KataGo should imitate.
	@SerializedName("overrideSettings")
	@Expose
	public OverrideSettings overrideSettings;

	public static class OverrideSettings {
        public Double maxTime;
        public String reportAnalysisWinratesAs;
		@SerializedName("humanSLProfile")
		@Expose
		public String humanSLProfile;

		@SerializedName("ignorePreRootHistory")
		@Expose
		public Boolean ignorePreRootHistory;

		@SerializedName("humanSLRootExploreProbWeightless")
		@Expose
		public Double humanSLRootExploreProbWeightless;

		@SerializedName("humanSLRootExploreProbWeightful")
		@Expose
		public Double humanSLRootExploreProbWeightful;

		@SerializedName("humanSLCpuctPermanent")
		@Expose
		public Double humanSLCpuctPermanent;

		@SerializedName("rootNumSymmetriesToSample")
		@Expose
		public Integer rootNumSymmetriesToSample;

		@SerializedName("humanSLPlaExploreProbWeightful")
		@Expose
		public Double humanSLPlaExploreProbWeightful;

		@SerializedName("humanSLOppExploreProbWeightful")
		@Expose
		public Double humanSLOppExploreProbWeightful;

		@SerializedName("useUncertainty")
		@Expose
		public Boolean useUncertainty;

		@SerializedName("subtreeValueBiasFactor")
		@Expose
		public Double subtreeValueBiasFactor;

		@SerializedName("useNoisePruning")
		@Expose
		public Boolean useNoisePruning;
	}

    public Node generateNode() {
		Node n = new Node(null);
		// set board from initialStones
		for (List<String> stone : initialStones) {
			String color = stone.get(0);
			String loc = stone.get(1);
			Point p = Intersection.gtp2point(loc);
			if (color.equals("B")) {
				n.board.board[p.x][p.y].stone = Intersection.BLACK;
			}
			else {
				n.board.board[p.x][p.y].stone = Intersection.WHITE;
			}
		}
		// add any moves
		if (moves != null) {
			for (List<String> move : moves) {
				String color = move.get(0);
				String loc = move.get(1);
				Point p = Intersection.gtp2point(loc);
				if (color.equals("B")) {
					n.board.board[p.x][p.y].stone = Intersection.BLACK;
				} else {
					n.board.board[p.x][p.y].stone = Intersection.WHITE;
				}
			}
		}

		return n;
    }

	public String printMoves() {
		String s = "";
		if (moves != null) {
			for (List<String> move : moves) {
				s += move.get(0) + " " + move.get(1) + "\n";
			}
		}
		return s;
	}

	public void setHumanSLrank(String rank) {
		if (overrideSettings == null) {
			overrideSettings = new OverrideSettings();
		}
		overrideSettings.humanSLProfile = "preaz_" + rank;
	}

	/**
	 * Set override settings. Only the non-null fields in the provided settings will be updated.
	 * @param settings OverrideSettings object with fields to update (null fields will be ignored)
	 */
	public void setOverrideSettings(OverrideSettings settings) {
		if (settings == null) {
			return;
		}
		if (overrideSettings == null) {
			overrideSettings = new OverrideSettings();
		}
		if (settings.humanSLProfile != null) {
			overrideSettings.humanSLProfile = settings.humanSLProfile;
		}
		if (settings.ignorePreRootHistory != null) {
			overrideSettings.ignorePreRootHistory = settings.ignorePreRootHistory;
		}
		if (settings.humanSLRootExploreProbWeightless != null) {
			overrideSettings.humanSLRootExploreProbWeightless = settings.humanSLRootExploreProbWeightless;
		}
		if (settings.humanSLRootExploreProbWeightful != null) {
			overrideSettings.humanSLRootExploreProbWeightful = settings.humanSLRootExploreProbWeightful;
		}
		if (settings.humanSLCpuctPermanent != null) {
			overrideSettings.humanSLCpuctPermanent = settings.humanSLCpuctPermanent;
		}
		if (settings.rootNumSymmetriesToSample != null) {
			overrideSettings.rootNumSymmetriesToSample = settings.rootNumSymmetriesToSample;
		}
		if (settings.humanSLPlaExploreProbWeightful != null) {
			overrideSettings.humanSLPlaExploreProbWeightful = settings.humanSLPlaExploreProbWeightful;
		}
		if (settings.humanSLOppExploreProbWeightful != null) {
			overrideSettings.humanSLOppExploreProbWeightful = settings.humanSLOppExploreProbWeightful;
		}
		if (settings.useUncertainty != null) {
			overrideSettings.useUncertainty = settings.useUncertainty;
		}
		if (settings.subtreeValueBiasFactor != null) {
			overrideSettings.subtreeValueBiasFactor = settings.subtreeValueBiasFactor;
		}
		if (settings.useNoisePruning != null) {
			overrideSettings.useNoisePruning = settings.useNoisePruning;
		}
	}
}
