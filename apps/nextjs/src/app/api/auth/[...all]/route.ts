import { auth } from "~/auth/server";
import { reportResponse } from "~/lib/report-response";

export const GET = reportResponse("auth", auth.handler);
export const POST = reportResponse("auth", auth.handler);
