package utopia.vigil.model.cached.scope

import utopia.flow.collection.immutable.Pair
import utopia.flow.collection.immutable.graph.Graph
import utopia.flow.generic.model.immutable.Value
import utopia.flow.operator.enumeration.End
import utopia.flow.operator.enumeration.End.{First, Last}
import utopia.flow.util.result.TryExtensions._
import utopia.flow.view.immutable.caching.Lazy
import utopia.vault.store.HasId
import utopia.vigil.database.VigilContext
import utopia.vigil.database.VigilContext._
import utopia.vigil.database.access.scope.relation.AccessScopeRelations
import utopia.vigil.database.access.scope.{AccessScope, AccessScopes}
import utopia.vigil.model.cached.scope.ScopeTarget.mappingsCache
import utopia.vigil.model.stored.scope.Scope

object ScopeTarget
{
	// ATTRIBUTES   -----------------------
	
	/**
	 * Stores scope mappings:
	 *      1. Scope ID to key
	 *      1. Scope key to ID
	 *      1. Scope relation graphs:
	 *          1. Parent ID to child ID
	 *          1. Child ID to parent ID
	 */
	private val mappingsCache = Lazy.volatile.resettable {
		connectionPool
			.tryWith { implicit c =>
				val scopes = AccessScopes.pull
				val links = AccessScopeRelations.values.parentAndChildIds
				
				val idByKey = scopes.iterator.map { s => s.key.toLowerCase -> s.id }.toMap
				val keyById = scopes.iterator.map { s => s.id -> s.key }.toMap
				val parentGraph = Graph.withConnections(links.iterator.map { link => (link.second, (), link.first) })
				val childGraph = Graph.withConnections(links.iterator.map { link => (link.first, (), link.second) })
				
				(idByKey, keyById, Pair(parentGraph, childGraph))
			}
			.getOrMap { error =>
				VigilContext.log(error, "Failed to read scope data from the DB")
				(Map[String, Int](), Map[Int, String](), Pair.twice(Graph.empty[Int, Unit]))
			}
	}
	
	
	// OTHER    ---------------------------
	
	/**
	 * @param value A value
	 * @return Scope target represented by the specified value
	 */
	def forValue(value: Value) = value.intOrString match {
		case Some(Left(id)) => this.id(id)
		case Some(Right(key)) => apply(key)
		case None => InvalidScope
	}
	
	/**
	 * @param scopeId ID of the targeted scope
	 * @return A scope target matching that ID
	 */
	def id(scopeId: Int): ScopeTarget = {
		if(scopeId <= 0)
			InvalidScope
		else
			new ScopeById(scopeId, validated = false)
	}
	/**
	 * @param key Key of the targeted scope (case-insensitive)
	 * @return A scope target matching that key
	 */
	def apply(key: String): ScopeTarget = {
		if (key.length > Scope.maxKeyLength)
			InvalidScope
		else
			new ScopeByKey(key)
	}
	
	/**
	 * Updates the cached data.
	 * Should be called if new scopes are added.
	 */
	def update() = mappingsCache.reset()
	/**
	 * Initializes the cached scope data.
	 * If this function is not called, the data is initialized lazily instead.
	 */
	def initialize(): Unit = mappingsCache.value
	
	private def idOfKey(key: String) = mappingsCache.value._1.get(key.toLowerCase)
	private def keyOfId(id: Int) = mappingsCache.value._2.getOrElse(id, "")
	
	private def validId(scopeId: Int): ScopeTarget = new ScopeById(scopeId, validated = true)
	
	
	// NESTED   ---------------------------
	
	/**
	 * Represents an invalid scope target
	 */
	object InvalidScope extends ScopeTarget
	{
		// ATTRIBUTES   -------------------
		
		override val isValid: Boolean = false
		override val id: Int = -1
		override val key: String = ""
		
		override val parentIdsIterator: Iterator[Int] = Iterator.empty
		override val grantedScopesIterator: Iterator[ScopeTarget] = Iterator.empty
		
		
		// IMPLEMENTED  ------------------
		
		override def toString: String = "invalid"
	}
	
	private class ScopeById(override val id: Int, validated: Boolean) extends ScopeTarget
	{
		// ATTRIBUTES   ------------------
		
		override lazy val key: String = keyOfId(id)
		override lazy val isValid: Boolean = validated || key.nonEmpty
		
		
		// IMPLEMENTED  ------------------
		
		override def toString: String = s"scope #$id"
	}
	private class ScopeByKey(override val key: String) extends ScopeTarget
	{
		// ATTRIBUTES   ------------------
		
		private lazy val _id = idOfKey(key)
		
		
		// IMPLEMENTED  ------------------
		
		override def id: Int = _id.getOrElse(-1)
		override def isValid: Boolean = _id.isDefined
		
		override def toString: String = key
	}
}

/**
 * Used for targeting specific scopes. Data may be acquired lazily.
 * @author Mikko Hilpinen
 * @since 01.05.2026, v0.1
 */
trait ScopeTarget extends HasId[Int]
{
	// ABSTRACT --------------------------
	
	/**
	 * @return Whether this is a valid scope
	 */
	def isValid: Boolean
	/**
	 * @return The key / identifier of this scope
	 */
	def key: String
	
	
	// COMPUTED --------------------------
	
	/**
	 * @return Access to this scope's data in the DB
	 */
	def access = AccessScope(id)
	
	/**
	 * @return An iterator that yields the IDs of all scopes granted by this scope
	 */
	def grantedScopeIdsIterator: Iterator[Int] = relatedIdsIterator(Last)
	/**
	 * @return An iterator that yields all scopes granted by this scope
	 */
	def grantedScopesIterator = grantedScopeIdsIterator.map(ScopeTarget.validId)
	/**
	 * @return An iterator that yields the IDs of all scopes that grant this scope
	 */
	def parentIdsIterator = relatedIdsIterator(First)
	/**
	 * @return An iterator that yields all scopes that grant this scope
	 */
	def parentsIterator = parentIdsIterator.map(ScopeTarget.validId)
	
	
	// IMPLEMENTED  ----------------------
	
	override def toString: String = key
	
	
	// OTHER    --------------------------
	
	/**
	 * @param other Another scope
	 * @return Whether this scope is contained within the specified scope
	 */
	def isUnder(other: ScopeTarget): Boolean = parentIdsIterator.contains(other.id)
	/**
	 * @param other Another scope
	 * @return Whether this scope contains the specified scope
	 */
	def contains(other: ScopeTarget) = other.isUnder(this)
	
	/**
	 * @param grantedScopeIds A set of scope IDs
	 * @return Whether this scope, or one of the parent scopes, is included in the specified set
	 */
	def isContainedWithin(grantedScopeIds: Set[Int]): Boolean =
		grantedScopeIds.contains(id) || parentIdsIterator.exists(grantedScopeIds.contains)
	
	/**
	 * @param targetSide Granted = Last, Parents = First
	 * @return An iterator that yields the related scope IDs
	 */
	private def relatedIdsIterator(targetSide: End) =
		mappingsCache.value._3(targetSide)(id).allNodesIterator.drop(1).map { _.value }
}
