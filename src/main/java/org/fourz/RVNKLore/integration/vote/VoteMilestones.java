package org.fourz.RVNKLore.integration.vote;

import org.bukkit.configuration.ConfigurationSection;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Vote milestone rules (#2601): "at N all-time votes, give lore item X". A milestone pays on the vote
 * that reaches it (total == N), once per player. It is never back-paid to players already past N.
 *
 * <pre>
 * voting:
 *   milestones:
 *     - id: votes_10          # [a-z0-9_]{1,32}, unique; the once-per-player key
 *       total: 10             # all-time vote total that triggers it
 *       item: "Field Notes"   # lore item name, or its numeric id
 *       message: "..."        # optional chat line; {item} is replaced
 * </pre>
 */
public final class VoteMilestones {

    static final Pattern ID = Pattern.compile("[a-z0-9_]{1,32}");

    /** One parsed milestone. */
    public record Milestone(String id, int total, String item, String message) { }

    private final List<Milestone> milestones;
    private final List<String> errors;

    private VoteMilestones(List<Milestone> milestones, List<String> errors) {
        this.milestones = List.copyOf(milestones);
        this.errors = List.copyOf(errors);
    }

    public static VoteMilestones none() {
        return new VoteMilestones(List.of(), List.of());
    }

    /** Parses {@code voting.milestones} (a list of maps). Bad entries are skipped and reported. */
    public static VoteMilestones parse(List<Map<?, ?>> raw) {
        List<Milestone> out = new ArrayList<>();
        List<String> errs = new ArrayList<>();
        Set<String> seen = new java.util.HashSet<>();
        if (raw == null) return new VoteMilestones(out, errs);
        int i = 0;
        for (Map<?, ?> m : raw) {
            i++;
            Object id = m.get("id"), total = m.get("total"), item = m.get("item"), msg = m.get("message");
            String sid = id == null ? "" : id.toString().trim();
            if (!ID.matcher(sid).matches()) { errs.add("milestone #" + i + ": bad id '" + sid + "'"); continue; }
            if (!seen.add(sid)) { errs.add("milestone " + sid + ": duplicate id"); continue; }
            int t;
            try { t = Integer.parseInt(String.valueOf(total).trim()); }
            catch (NumberFormatException e) { errs.add("milestone " + sid + ": total is not a number"); continue; }
            if (t < 1) { errs.add("milestone " + sid + ": total must be at least 1"); continue; }
            String sitem = item == null ? "" : item.toString().trim();
            if (sitem.isEmpty()) { errs.add("milestone " + sid + ": no item"); continue; }
            out.add(new Milestone(sid, t, sitem, msg == null ? null : msg.toString()));
        }
        return new VoteMilestones(out, errs);
    }

    /** Parses from the plugin config's {@code voting} section. */
    public static VoteMilestones fromConfig(ConfigurationSection voting) {
        if (voting == null) return none();
        return parse(voting.getMapList("milestones"));
    }

    /** Milestones that pay at this all-time total and the player has not been paid yet. */
    public List<Milestone> due(int allTimeTotal, Set<String> alreadyPaid) {
        List<Milestone> out = new ArrayList<>();
        for (Milestone m : milestones) {
            if (m.total() == allTimeTotal && !alreadyPaid.contains(m.id())) out.add(m);
        }
        return out;
    }

    public List<Milestone> all() { return milestones; }
    public List<String> errors() { return errors; }
    public boolean isEmpty() { return milestones.isEmpty(); }
}
