package com.vincenthzr.locationspoofer.data.db
class SavedRouteEntity(val name: String, val pointsJson: String)
class SavedRouteDao {
    fun getAllSavedRoutes() = kotlinx.coroutines.flow.emptyFlow<List<SavedRouteEntity>>()
    suspend fun getAllSavedRoutesList() = emptyList<SavedRouteEntity>()
    suspend fun insertSavedRoute(route: SavedRouteEntity) = Unit
    suspend fun deleteSavedRoute(route: SavedRouteEntity) = Unit
}
