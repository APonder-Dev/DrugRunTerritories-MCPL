/*
 * DrugRunTerritories - Copyright (c) Anthony Ponder / APonder.dev
 */
package dev.aponder.drugrun.territories.core;

import dev.aponder.drugrun.territories.api.FactionRelation;
import dev.aponder.drugrun.territories.faction.FactionProvider;
import dev.aponder.drugrun.territories.faction.FactionRef;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.ServicePriority;

/**
 * Registers DrugRunCore's {@code FactionProvider} service backed by this plugin's FactionsUUID view, so
 * Loot Keys can run its same-faction and ally farming checks.
 *
 * <p>DrugRunCore is not a compile-time dependency. Its interface is loaded from DrugRunCore's own class
 * loader and implemented with a dynamic proxy. When DrugRunCore is absent or its API differs, nothing is
 * registered and DrugRunCore keeps its own fail-closed behaviour.</p>
 */
public final class CoreFactionBridge {

    static final String PROVIDER = "dev.aponder.drugruncore.integration.territory.FactionProvider";
    static final String RELATION = "dev.aponder.drugruncore.integration.territory.FactionRelation";

    private CoreFactionBridge() {
    }

    /** @return true when the provider was registered */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static boolean register(Plugin owner, Plugin core, FactionProvider factions, Logger log) {
        try {
            ClassLoader loader = core.getClass().getClassLoader();
            Class<Object> api = (Class<Object>) Class.forName(PROVIDER, true, loader);
            Class<? extends Enum> relationType = (Class<? extends Enum>) Class.forName(RELATION, true, loader).asSubclass(Enum.class);
            Object provider = Proxy.newProxyInstance(loader, new Class<?>[] {api}, new Handler(factions, relationType));
            owner.getServer().getServicesManager().register(api, provider, owner, ServicePriority.Normal);
            return true;
        } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
            log.log(Level.WARNING, "Could not register the DrugRunCore FactionProvider; Loot Keys will skip faction checks", e);
            return false;
        }
    }

    /** Maps this plugin's relation onto DrugRunCore's enum constant of the same name. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    static Object toCore(Class<? extends Enum> relationType, FactionRelation relation) {
        return Enum.valueOf((Class) relationType, relation == null ? "UNKNOWN" : relation.name());
    }

    static final class Handler implements InvocationHandler {
        private final FactionProvider factions;
        @SuppressWarnings("rawtypes")
        private final Class<? extends Enum> relationType;

        @SuppressWarnings("rawtypes")
        Handler(FactionProvider factions, Class<? extends Enum> relationType) {
            this.factions = factions;
            this.relationType = relationType;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            switch (method.getName()) {
                case "name":
                    return "DrugRunTerritories";
                case "relation":
                    return relation((UUID) args[0], (UUID) args[1]);
                case "factionId":
                    return factionId((UUID) args[0]);
                case "isFriendlyFireBlocked": {
                    Object r = relation((UUID) args[0], (UUID) args[1]);
                    String n = ((Enum<?>) r).name();
                    return n.equals("SAME_FACTION") || n.equals("ALLY") || n.equals("TRUCE");
                }
                case "hashCode":
                    return System.identityHashCode(proxy);
                case "equals":
                    return proxy == args[0];
                case "toString":
                    return "DrugRunTerritories FactionProvider bridge";
                default:
                    throw new UnsupportedOperationException(method.getName());
            }
        }

        private Object relation(UUID first, UUID second) {
            try {
                if (!factions.available()) {
                    return unknown();
                }
                return toCore(relationType, factions.relation(first, second));
            } catch (RuntimeException e) {
                return unknown(); // includes FactionLookupException: DrugRunCore fails closed on UNKNOWN
            }
        }

        private Optional<String> factionId(UUID player) {
            try {
                return factions.available() ? factions.factionOf(player).map(FactionRef::id) : Optional.empty();
            } catch (RuntimeException e) {
                return Optional.empty();
            }
        }

        private Object unknown() {
            return toCore(relationType, null);
        }
    }
}
