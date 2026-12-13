import { Suspense } from "react"

import { TenantOnlyGate } from "@/components/auth/tenant-only-gate"

import { TasksContent } from "./tasks-content"

export default function MyTasksPage() {
  return (
    <Suspense fallback={null}>
      <TenantOnlyGate>
        <TasksContent />
      </TenantOnlyGate>
    </Suspense>
  )
}
