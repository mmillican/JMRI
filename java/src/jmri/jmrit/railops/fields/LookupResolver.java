package jmri.jmrit.railops.fields;

import javax.annotation.CheckForNull;

import jmri.jmrit.railops.api.model.EntityType;

/**
 * Maps lookup values between JMRI names and RailOps IDs, from the lookup links.
 */
public interface LookupResolver {

    /**
     * @param type   {@link EntityType#RAILROAD}, {@link EntityType#CAR_TYPE} or
     *               {@link EntityType#LOCOMOTIVE_MODEL}
     * @param jmriName the JMRI name, already normalized
     * @return the RailOps ID, or null when the name is not mapped
     */
    @CheckForNull
    String railOpsId(EntityType type, String jmriName);

    /**
     * @param type       as for {@link #railOpsId}
     * @param railOpsId  the RailOps ID
     * @return the JMRI name to write (the primary link's value), or null when not mapped
     */
    @CheckForNull
    String jmriName(EntityType type, String railOpsId);
}
